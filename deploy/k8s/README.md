# Kubernetes 部署

以 kustomize 部署的最小配置：namespace、MariaDB、MinIO、兩個模擬器（sim-runtime）、backend、frontend。
監控元件未包含於此，建議另以 kube-prometheus-stack Helm chart 部署。

| 檔案 | 內容 |
|---|---|
| `namespace.yaml` | `arm-ops` namespace |
| `mariadb.yaml`、`minio.yaml` | 資料庫與物件儲存（含 PVC） |
| `sim-runtime.yaml` | 兩個模擬器，各自為獨立的 Deployment 與 Service（後端以 URL 指定模擬器） |
| `backend.yaml` | 後端 ConfigMap、Deployment（readiness / liveness probe）、Service |
| `frontend.yaml` | 前端 Deployment 與 Service |

## 部署步驟

以下以本機叢集為例（Docker Desktop 內建 Kubernetes、kind、k3d 或 minikube 皆可）。

```bash
# 1. 建置映像並載入叢集（kind 範例；Docker Desktop 可直接使用本機映像）
docker compose build backend frontend sim-runtime-1
kind load docker-image arm-ops-platform-backend arm-ops-platform-frontend arm-ops-platform-sim-runtime

# 2. 建立 Secret（請勿將實際密碼提交至版本控制）
kubectl apply -f deploy/k8s/namespace.yaml
kubectl -n arm-ops create secret generic arm-ops-secrets \
  --from-literal=DB_PASSWORD=<資料庫密碼> \
  --from-literal=DB_ROOT_PASSWORD=<資料庫 root 密碼> \
  --from-literal=JWT_SECRET="$(openssl rand -base64 48)" \
  --from-literal=ADMIN_PASSWORD=<管理員密碼> \
  --from-literal=S3_ACCESS_KEY=armops \
  --from-literal=S3_SECRET_KEY=<物件儲存密碼>

# 3. 套用其餘資源
kubectl apply -k deploy/k8s

# 4. 確認狀態並連線
kubectl -n arm-ops get pods -w
kubectl -n arm-ops port-forward svc/frontend 8080:80     # http://localhost:8080
```

若使用 GHCR 上已發佈的映像，請將各 Deployment 的 `image` 改為 `ghcr.io/<owner>/arm-ops-<service>:<version>`，
或在 `kustomization.yaml` 以 `images:` 覆寫。

## 擴充模擬器

每個模擬器同時模擬一支手臂。需要更多模擬器時，複製 `sim-runtime.yaml` 中的一組 Deployment 與 Service（例如 `sim-runtime-3`），
並將其 URL 加入 `backend.yaml` 中 ConfigMap 的 `SIM_RUNTIMES`。

## 維運

| 操作 | 指令 |
|---|---|
| 查看後端日誌 | `kubectl -n arm-ops logs deploy/backend -f` |
| 重新啟動模擬器（後端會自動重新載入手臂） | `kubectl -n arm-ops rollout restart deploy/sim-runtime-1` |
| 重新啟動後端（執行中的任務會標記為失敗） | `kubectl -n arm-ops rollout restart deploy/backend` |
| 檢查 Pod 事件 | `kubectl -n arm-ops describe pod <name>` |

後端目前僅支援單一副本，請勿將 `backend` 的 `replicas` 調高。
