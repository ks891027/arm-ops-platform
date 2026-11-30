# 上傳 URDF，在網頁裡模擬任何一家的手臂

**沒有實機也能做任務**：上傳任何一家手臂的 URDF（加上 mesh），平台會自動產生 MoveIt 設定、
啟動一個模擬手臂，接著就能在網頁上用 Scratch 式的積木組合任務，並看著 3D 手臂執行。

```
瀏覽器 ──上傳 .zip──▶ Spring Boot ──解析 / 驗證 URDF──▶ MinIO（存原始檔）
                         │
                         │ POST /api/model（URDF + mesh + 參數打包成 zip）
                         ▼
                  sim-runtime（Docker，ROS 2 Humble）
                    generator.py  → SRDF、kinematics、joint_limits、ros2_controllers…
                    ros2 launch   → robot_state_publisher + ros2_control（mock 硬體）+ move_group
                    HTTP :8090    → 和 arm_interface web_console 同一套 API
```

後端連模擬手臂和連真機用的是**同一個 `RobotGateway`**，任務執行器完全不需要知道對面是不是模擬的。

## 1. 使用流程

1. **模型與模擬** 頁上傳 `.zip`（URDF + meshes，可附 `robot.yaml`）或單一 `.urdf`。
   - xacro 要先轉成 URDF：`ros2 run xacro xacro robot.urdf.xacro > robot.urdf`
2. 檢查 3D 預覽：拖拉每個關節的滑桿，確認轉向與極限正確。
3. 設定模擬參數：base / tip link、TCP 偏移、Home 姿態、加速度、地板、障礙物、允許碰撞的 link 組合。
4. 按 **建立模擬手臂**：後端挑一個空的 sim-runtime 槽位，把模型推過去，約 10–20 秒後變成 `idle:`。
5. **任務** 頁 → **新增積木程式**，拖積木組合任務 → **儲存並執行**。
   執行中的積木會亮起來，3D 手臂即時移動並畫出 TCP 軌跡，「輸出訊息」積木會印在主控台。
   失敗時，出錯的那塊積木會掛上警告。

### robot.yaml（選填）

放在 zip 裡，上傳時讀進來當預設參數，之後都能在頁面上修改：

```yaml
urdf: urdf/my_arm.urdf                 # zip 裡有多個 .urdf 時指定
base_link: base_link
tip_link: tool0
tcp_offset: [0, 0, 0.10, 0, 0, 0]      # 從 tip_link 算起，公尺 / 弧度
home_pose: [0, -0.5, 1.2, 0, 1.0, 0]   # 每個手臂關節一個值（弧度）
max_acceleration: 2.0                  # rad/s²
floor: true
obstacles:
  - { name: table, size: [0.6, 0.8, 0.02], position: [0.5, 0, 0.3] }
allowed_collisions:
  - [left_finger, right_finger]
```

## 2. 上傳時後端做什麼（`backend/.../models/`）

| 步驟 | 類別 | 重點 |
|---|---|---|
| 讀 zip | `ModelPackageReader` | 最多 3000 個檔案、總計 500 MB、單檔 200 MB（防 zip bomb）；拒絕 `..` 與絕對路徑（防 zip slip） |
| 解析 URDF | `UrdfParser` | 關閉 DOCTYPE（防 XXE）；找出 root link、關節鏈、手臂關節 |
| 找 mesh | `ModelPackageReader#resolveMesh` | 支援 `package://pkg/...`、相對路徑、`file://`；找不到的 mesh 會從 URDF 移除並列為警告 |
| 猜 tip | `UrdfStructure#guessTip` | 沿著鏈往下走，遇到分岔（例如兩根手指）就停在分岔前的 link |
| 檢查 | `RobotModelService` | 沒有碰撞幾何、沒有速度限制、mimic 關節……都列成警告，不擋上傳 |
| 存檔 | `ObjectStore`（MinIO） | 原始檔存 MinIO，結構與參數存 MariaDB；DB 寫入失敗會刪掉已上傳的物件（補償） |

## 3. 自動產生 MoveIt 設定（`sim-runtime/sim_runtime/generator.py`）

| 產生的檔案 | 內容 |
|---|---|
| `robot.urdf` | mesh 改成本機 `file://`；移除廠商的 `<ros2_control>` / gazebo / transmission；換成 `mock_components/GenericSystem`；加上 `armops_tcp`、地板、障礙物（都是 root 上的 fixed link） |
| `robot.srdf` | 規劃群組 `arm`（base → tcp）；**只**停用「相鄰」與「剛性連在一起」的 link 對 |
| `kinematics.yaml` | KDL，timeout 0.1 s |
| `joint_limits.yaml` | URDF 的速度限制 + 頁面設定的加速度；Pilz 需要的笛卡兒限制 |
| `ros2_controllers.yaml` | `joint_state_broadcaster` + `arm_controller`（JointTrajectoryController） |
| `meta.json` | 群組、控制器、關節、home、警告，給 bridge 與後端用 |

**為什麼不自動算「永遠不會碰撞」（Never）的 link 對？**
MoveIt Setup Assistant 會隨機取樣，把「從沒撞過」的組合停用。但取樣不夠時，會把其實會撞的組合也停用，
規劃出來的路徑就會讓手臂撞到自己。這裡選擇保守：只停用一定安全的組合，
其他在 zero / home 姿態就互相接觸的 link 會**列成警告**，由使用者判斷是否無害，再加進「允許碰撞」。

## 4. 模擬執行（`sim-runtime/sim_runtime/bridge.py`）

sim-runtime 實作和 arm_interface web_console 相同的 HTTP API，並加上幾個擴充欄位：

| API | 說明 |
|---|---|
| `GET /api/state` | 關節角、`arm_status`、TCP 位姿（TF）、IO、目前 motion 的 id 與狀態 |
| `POST /api/plan` | `type`: `joints` / `pose` / `relative`；`motion`: `PTP` / `LIN` / `FREE`；`velocity` 1–100 % |
| `POST /api/execute` | 執行預覽，回傳 `motion_id` |
| `POST /api/arm_control` | `cancel` / `stop`（latch）/ `clear` |
| `POST /api/io` | 模擬夾爪等數位輸出 |
| `GET` / `POST /api/model` | 讀取載入狀態與警告 / 換一個模型 |

規劃方式：

- **PTP / LIN**：Pilz industrial motion planner。位姿目標先呼叫 `/compute_ik`（避開碰撞）解出關節角，
  再交給 Pilz。原因是 Pilz LIN 自己解 IK 時常失敗。
- **FREE**：OMPL RRTConnect，會繞過障礙物。
- 失敗訊息會說明原因，例如「目標位姿無法到達或會碰撞」「LIN 路徑被擋住，試試 FREE」。

**motion id**：每次執行都有遞增的 id。後端等的是「**這個** id 的結束狀態」，
不會把上一個動作留下的 `finish:` 誤判成這一步已經完成（真機沒有這個欄位，所以仍沿用 grace time 的判斷）。

**網路隔離**：容器設定 `ROS_LOCALHOST_ONLY=1` 與獨立的 `ROS_DOMAIN_ID`，模擬手臂的 DDS 流量不會跑到
現場網路上，也就不會被真機的節點看到。

## 5. 積木程式（`frontend/src/blocks.ts` → `backend/.../programs/`）

| 類別 | 積木 |
|---|---|
| 動作 | 移動到位置（保持目前姿態）、移動到位姿（xyz + rpy）、相對移動、移動到已存姿態、移動到關節角、回 Home |
| 設定 | 速度 %、夾爪開／關、等待秒數、輸出訊息 |
| 控制 | 重複 N 次、for 迴圈、如果／否則 |
| 資料 | 變數、四則運算、比較、邏輯、數學函式、目前 TCP 座標、字串串接 |

流程：

1. 前端 `compile()` 把 Blockly workspace 轉成 JSON AST，每個節點帶著積木 id。
   workspace 本身也一起存，下次打開能還原排版。
2. 後端 `ProgramParser` **重新驗證一次**（不信任前端）：節點上限 5000、深度上限 30、型別檢查。
3. `ProgramInterpreter` 在伺服器端執行：單位轉換（mm / 度 → m / rad）、
   步數上限 200,000、動作上限 20,000、單次等待上限 1 小時，防止無窮迴圈。
4. 每個動作透過 `MissionExecutor.Host` 呼叫 `RobotGateway`，並把目前積木 id 推到 `/topic/runs`，
   前端用它高亮積木；錯誤會帶 `blockId`，前端把警告掛到那一塊。

Java 這邊用 **sealed interface + record + pattern matching switch**（Java 21）表示 AST：

```java
// programs/Program.java（節錄）
public sealed interface Stmt {}
public record Repeat(String id, Expr times, List<Stmt> body) implements Stmt {}

// programs/ProgramInterpreter.java（節錄）
switch (statement) {
    case Program.MovePose m -> move(m.id(), new MotionCommand.PoseMove(
            List.of(mm(m.x(), m.id()), mm(m.y(), m.id()), mm(m.z(), m.id())),
            List.of(deg(m.roll(), m.id()), deg(m.pitch(), m.id()), deg(m.yaw(), m.id())),
            m.motion(), velocity()));
    case Program.Repeat m -> { /* 檢查次數上限後重複執行 m.body() */ }
    // ……sealed：漏掉任何一種敘述，編譯器就會報錯
}
```

## 6. 部署與槽位

- 每個 sim-runtime 容器同時只能跑一台模擬手臂（一個 MoveIt）。後端用 `SIM_RUNTIMES`
  列出可用的容器（compose 預設 2 個：`:8093`、`:8094`），停用模擬手臂就能釋放槽位。
- sim-runtime 重啟後模型會不見（狀態 `unloaded:`），後端的 poller 偵測到後會自動重新推送（30 秒節流）。
- 模型載入中（`loading:`）時不能開始任務，API 回 409。
- Kubernetes：`deploy/k8s/sim-runtime.yaml`。

## 7. 實測過的手臂

| 模型 | 來源 | 結果 |
|---|---|---|
| demo-6dof | `sim-runtime/samples/demo-6dof`（無 mesh，基本幾何） | 3 次迴圈的取放程式（10 個動作）成功 |
| Dobot CR10AF | 廠商 URDF + STL | 6 軸、tip 自動選到 `J6`；設定 Home 之後程式成功 |
| Franka Panda | `moveit_resources_panda_description`（DAE / STL、mimic 手指） | 7 軸、tip 自動選到 `panda_hand`；把兩根手指加進允許碰撞後程式成功 |

從這些模型學到的事：

- **Zero 姿態常是奇異點**（例如 CR10AF 在全零時手臂筆直朝上），Pilz 解不出來。請設定一個正常的 Home。
- **夾爪手指在所有姿態都互相接觸**，不加進允許碰撞就會「找不到不碰撞的 IK 解」。檢查結果會列出這些組合。
- 沒有速度限制的關節會用 1.0 rad/s，並列成警告。

## 8. 限制

| 限制 | 說明 |
|---|---|
| 只接受 URDF | xacro 要先展開；不支援 SDF / MJCF |
| DAE 材質貼圖不載入 | 幾何和顏色正常（貼圖需要帶 token 下載，第一版沒做） |
| mimic 關節不模擬 | mock 硬體會忽略；手指張合目前用 IO 狀態表示，不會在 3D 裡動 |
| 沒有物理 | 不模擬重力、接觸力、夾取物件；只檢查幾何碰撞 |
| 一個容器一台手臂 | 要同時跑更多台，就多開幾個 sim-runtime |
| 只控制模擬手臂 | 積木程式也能派給真機，但這個專案的定位是模擬，真機請另外做現場驗證 |
