/**
 * Scratch-like blocks for robot programs (Blockly) and the compiler that turns
 * a workspace into the program JSON the backend runs (see backend
 * programs/Program.java). Units shown to the user: mm, degrees, seconds, %.
 *
 * Every compiled statement carries its block id, so the backend can tell the
 * editor which block is running or failed.
 */
import * as Blockly from "blockly/core";
import "blockly/blocks";
import * as ZhHant from "blockly/msg/zh-hant";

Blockly.setLocale(ZhHant as unknown as { [key: string]: string });

export interface CompileError { blockId: string | null; message: string }
export interface CompileResult { program: { body: unknown[] }; errors: CompileError[] }

/** Saved poses offered in the "move to pose" dropdown; refreshed before the editor opens. */
let poseOptions: [string, string][] = [["（尚無姿態）", "-1"]];
export function setPoseOptions(poses: { id: number; name: string; joints: number[] }[]) {
  poseOptions = poses.length ? poses.map((p) => [`${p.name}（${p.joints.length} 軸）`, String(p.id)]) : [["（尚無姿態）", "-1"]];
}

const MOTION: [string, string][] = [["PTP 點到點", "PTP"], ["LIN 直線", "LIN"], ["FREE 自動避障", "FREE"]];
const MOTION_COLOUR = 210;

// Blockly ids may contain "#" and most other punctuation, but never a space,
// so a space safely separates a block id from its else-if branch number.
const BRANCH_SEPARATOR = " ";

export const sourceBlockId = (id: string) => id.split(BRANCH_SEPARATOR)[0];
const ROBOT_COLOUR = 160;

Blockly.common.defineBlocks(Blockly.common.createBlockDefinitionsFromJsonArray([
  {
    type: "armops_start",
    message0: "▶ 程式開始",
    nextStatement: null,
    colour: 45,
    tooltip: "從這裡開始往下執行。沒有接在它下面的積木不會執行。",
  },
  {
    type: "armops_move_position",
    message0: "移動到 X %1 Y %2 Z %3 mm 方式 %4",
    args0: [
      { type: "input_value", name: "X", check: "Number" },
      { type: "input_value", name: "Y", check: "Number" },
      { type: "input_value", name: "Z", check: "Number" },
      { type: "field_dropdown", name: "MOTION", options: MOTION },
    ],
    inputsInline: true,
    previousStatement: null,
    nextStatement: null,
    colour: MOTION_COLOUR,
    tooltip: "把工具中心點移到場景（世界）座標的位置，工具姿態保持不變。任何手臂都能直接用。",
  },
  {
    type: "armops_move_pose",
    message0: "移動到 X %1 Y %2 Z %3 mm",
    args0: [
      { type: "input_value", name: "X", check: "Number" },
      { type: "input_value", name: "Y", check: "Number" },
      { type: "input_value", name: "Z", check: "Number" },
    ],
    message1: "姿態 R %1 P %2 Y %3 °  方式 %4",
    args1: [
      { type: "input_value", name: "ROLL", check: "Number" },
      { type: "input_value", name: "PITCH", check: "Number" },
      { type: "input_value", name: "YAW", check: "Number" },
      { type: "field_dropdown", name: "MOTION", options: MOTION },
    ],
    inputsInline: true,
    previousStatement: null,
    nextStatement: null,
    colour: MOTION_COLOUR,
    tooltip: "把工具中心點（TCP）移到場景（世界）座標的位置。R=180、P=0 代表工具朝下。",
  },
  {
    type: "armops_move_relative",
    message0: "相對移動 ΔX %1 ΔY %2 ΔZ %3 mm 方式 %4",
    args0: [
      { type: "input_value", name: "DX", check: "Number" },
      { type: "input_value", name: "DY", check: "Number" },
      { type: "input_value", name: "DZ", check: "Number" },
      { type: "field_dropdown", name: "MOTION", options: [["LIN 直線", "LIN"], ["PTP 點到點", "PTP"], ["FREE 自動避障", "FREE"]] },
    ],
    inputsInline: true,
    previousStatement: null,
    nextStatement: null,
    colour: MOTION_COLOUR,
    tooltip: "從目前位置沿場景（世界）X/Y/Z 軸移動，姿態不變。",
  },
  {
    type: "armops_move_saved_pose",
    message0: "移動到姿態 %1 依 %2 方式 %3",
    args0: [
      { type: "field_dropdown", name: "POSE", options: () => poseOptions },
      { type: "field_dropdown", name: "TARGET", options: [["工具位置", "tool"], ["關節角", "joints"]] },
      { type: "field_dropdown", name: "MOTION", options: MOTION },
    ],
    previousStatement: null,
    nextStatement: null,
    colour: MOTION_COLOUR,
    tooltip: "移到存好的姿態。工具位置：任何手臂都能用（只要搆得到）；關節角：軸數要相同。",
  },
  {
    type: "armops_move_joints",
    message0: "移動關節到 %1 ° 方式 %2",
    args0: [
      { type: "field_input", name: "JOINTS", text: "0, 30, 60, 90, 0, 0" },
      { type: "field_dropdown", name: "MOTION", options: MOTION },
    ],
    previousStatement: null,
    nextStatement: null,
    colour: MOTION_COLOUR,
    tooltip: "每個關節的角度（度），用逗號分開，數量要和手臂軸數相同。",
  },
  {
    type: "armops_move_home",
    message0: "回到 Home 方式 %1",
    args0: [{ type: "field_dropdown", name: "MOTION", options: MOTION }],
    previousStatement: null,
    nextStatement: null,
    colour: MOTION_COLOUR,
  },
  {
    type: "armops_set_speed",
    message0: "設定速度 %1 %",
    args0: [{ type: "input_value", name: "PERCENT", check: "Number" }],
    previousStatement: null,
    nextStatement: null,
    colour: ROBOT_COLOUR,
    tooltip: "之後的移動使用最高速度的幾 %（1–100）。預設 30%。",
  },
  {
    type: "armops_set_tool",
    message0: "夾爪 %1",
    args0: [{ type: "field_dropdown", name: "STATE", options: [["閉合", "close"], ["打開", "open"]] }],
    previousStatement: null,
    nextStatement: null,
    colour: ROBOT_COLOUR,
  },
  {
    type: "armops_wait",
    message0: "等待 %1 秒",
    args0: [{ type: "input_value", name: "SECONDS", check: "Number" }],
    previousStatement: null,
    nextStatement: null,
    colour: ROBOT_COLOUR,
  },
  {
    type: "armops_log",
    message0: "輸出訊息 %1",
    args0: [{ type: "input_value", name: "MESSAGE" }],
    previousStatement: null,
    nextStatement: null,
    colour: ROBOT_COLOUR,
    tooltip: "在執行紀錄的主控台顯示文字或數值。",
  },
  {
    type: "armops_tcp",
    message0: "目前 TCP %1 (mm)",
    args0: [{ type: "field_dropdown", name: "AXIS", options: [["X", "x"], ["Y", "y"], ["Z", "z"]] }],
    output: "Number",
    colour: ROBOT_COLOUR,
  },
]));

const num = (value: number) => ({ kind: "block", type: "math_number", fields: { NUM: value } });
const shadow = (value: number) => ({ shadow: { type: "math_number", fields: { NUM: value } } });

export const toolbox = {
  kind: "categoryToolbox",
  contents: [
    {
      kind: "category", name: "動作", colour: String(MOTION_COLOUR), contents: [
        { kind: "block", type: "armops_move_position", inputs: { X: shadow(450), Y: shadow(0), Z: shadow(200) } },
        { kind: "block", type: "armops_move_pose", inputs: { X: shadow(450), Y: shadow(0), Z: shadow(200), ROLL: shadow(180), PITCH: shadow(0), YAW: shadow(0) } },
        { kind: "block", type: "armops_move_relative", inputs: { DX: shadow(0), DY: shadow(0), DZ: shadow(-50) } },
        { kind: "block", type: "armops_move_saved_pose" },
        { kind: "block", type: "armops_move_joints" },
        { kind: "block", type: "armops_move_home" },
      ],
    },
    {
      kind: "category", name: "手臂", colour: String(ROBOT_COLOUR), contents: [
        { kind: "block", type: "armops_set_speed", inputs: { PERCENT: shadow(50) } },
        { kind: "block", type: "armops_set_tool" },
        { kind: "block", type: "armops_wait", inputs: { SECONDS: shadow(1) } },
        { kind: "block", type: "armops_log", inputs: { MESSAGE: { shadow: { type: "text", fields: { TEXT: "完成一輪" } } } } },
        { kind: "block", type: "armops_tcp" },
        { kind: "block", type: "armops_start" },
      ],
    },
    {
      kind: "category", name: "流程", colour: "120", contents: [
        { kind: "block", type: "controls_repeat_ext", inputs: { TIMES: shadow(3) } },
        { kind: "block", type: "controls_for", inputs: { FROM: shadow(1), TO: shadow(3), BY: shadow(1) } },
        { kind: "block", type: "controls_if" },
        { kind: "block", type: "controls_if", extraState: { hasElse: true } },
      ],
    },
    {
      kind: "category", name: "邏輯", colour: "210", contents: [
        { kind: "block", type: "logic_compare" },
        { kind: "block", type: "logic_operation" },
        { kind: "block", type: "logic_negate" },
        { kind: "block", type: "logic_boolean" },
      ],
    },
    {
      kind: "category", name: "數學", colour: "230", contents: [
        num(0),
        { kind: "block", type: "math_arithmetic", inputs: { A: shadow(1), B: shadow(1) } },
        { kind: "block", type: "math_modulo", inputs: { DIVIDEND: shadow(10), DIVISOR: shadow(3) } },
        { kind: "block", type: "math_round", inputs: { NUM: shadow(3.1) } },
        { kind: "block", type: "math_single", fields: { OP: "ABS" }, inputs: { NUM: shadow(-5) } },
        { kind: "block", type: "math_trig", fields: { OP: "SIN" }, inputs: { NUM: shadow(30) } },
      ],
    },
    {
      kind: "category", name: "文字", colour: "160", contents: [
        { kind: "block", type: "text" },
        { kind: "block", type: "text_join" },
      ],
    },
    { kind: "category", name: "變數", colour: "330", custom: "VARIABLE" },
  ],
};

/** New programs start with a small, runnable example: pick up from three spots in a row. */
export const starterWorkspace = {
  blocks: {
    languageVersion: 0,
    blocks: [{
      type: "armops_start", x: 30, y: 30,
      next: { block: {
        type: "armops_set_speed", inputs: { PERCENT: shadow(60) },
        next: { block: {
          type: "controls_for", fields: { VAR: { id: "var_i" } },
          inputs: {
            FROM: shadow(0), TO: shadow(2), BY: shadow(1),
            DO: { block: {
              type: "armops_move_position", fields: { MOTION: "PTP" },
              inputs: {
                X: shadow(450),
                Y: { block: { type: "math_arithmetic", fields: { OP: "MULTIPLY" },
                  inputs: { A: { block: { type: "variables_get", fields: { VAR: { id: "var_i" } } } }, B: shadow(100) } } },
                Z: shadow(250),
              },
              next: { block: {
                type: "armops_move_relative", fields: { MOTION: "LIN" }, inputs: { DX: shadow(0), DY: shadow(0), DZ: shadow(-80) },
                next: { block: {
                  type: "armops_set_tool", fields: { STATE: "close" },
                  next: { block: {
                    type: "armops_move_relative", fields: { MOTION: "LIN" }, inputs: { DX: shadow(0), DY: shadow(0), DZ: shadow(80) },
                    next: { block: {
                      type: "armops_log",
                      inputs: { MESSAGE: { block: { type: "text_join", extraState: { itemCount: 2 }, inputs: {
                        ADD0: { block: { type: "text", fields: { TEXT: "完成第 " } } },
                        ADD1: { block: { type: "variables_get", fields: { VAR: { id: "var_i" } } } },
                      } } } },
                    } },
                  } },
                } },
              } },
            } },
          },
          next: { block: { type: "armops_move_home", fields: { MOTION: "PTP" } } },
        } },
      } },
    }],
  },
  variables: [{ name: "i", id: "var_i" }],
};

// ---------------------------------------------------------------------- compiler

export function compile(workspace: Blockly.Workspace): CompileResult {
  const errors: CompileError[] = [];
  const starts = workspace.getTopBlocks(true).filter((b) => b.type === "armops_start");
  if (starts.length !== 1) {
    errors.push({ blockId: starts[1]?.id ?? null, message: starts.length ? "只能有一個「程式開始」積木" : "需要一個「▶ 程式開始」積木" });
    return { program: { body: [] }, errors };
  }

  const fail = (block: Blockly.Block, message: string) => {
    errors.push({ blockId: block.id, message });
    return { num: 0 };
  };

  const variableName = (block: Blockly.Block, field = "VAR") =>
    workspace.getVariableById(block.getFieldValue(field))?.getName() ?? block.getFieldValue(field);

  const value = (block: Blockly.Block, input: string, label: string): unknown => {
    const target = block.getInputTargetBlock(input);
    return target ? expr(target) : fail(block, `「${label}」沒有填`);
  };

  const expr = (b: Blockly.Block): unknown => {
    switch (b.type) {
      case "math_number": return { num: Number(b.getFieldValue("NUM")) };
      case "text": return { text: b.getFieldValue("TEXT") };
      case "logic_boolean": return { bool: b.getFieldValue("BOOL") === "TRUE" };
      case "variables_get": return { var: variableName(b) };
      case "armops_tcp": return { tcp: b.getFieldValue("AXIS") };
      case "math_arithmetic": {
        const op = { ADD: "+", MINUS: "-", MULTIPLY: "*", DIVIDE: "/", POWER: "^" }[b.getFieldValue("OP") as string];
        return { op, a: value(b, "A", "左邊"), b: value(b, "B", "右邊") };
      }
      case "math_modulo": return { op: "%", a: value(b, "DIVIDEND", "被除數"), b: value(b, "DIVISOR", "除數") };
      case "math_round": {
        const fn = { ROUND: "round", ROUNDUP: "ceil", ROUNDDOWN: "floor" }[b.getFieldValue("OP") as string];
        return { fn, a: value(b, "NUM", "數值") };
      }
      case "math_single": {
        const op = b.getFieldValue("OP");
        if (op === "NEG") return { op: "*", a: { num: -1 }, b: value(b, "NUM", "數值") };
        const fn = { ROOT: "sqrt", ABS: "abs" }[op as string];
        return fn ? { fn, a: value(b, "NUM", "數值") } : fail(b, "這個數學運算不支援，只能用 √、絕對值、負號");
      }
      case "math_trig": {
        const fn = { SIN: "sin", COS: "cos" }[b.getFieldValue("OP") as string];
        return fn ? { fn, a: value(b, "NUM", "角度") } : fail(b, "只支援 sin 和 cos");
      }
      case "logic_compare": {
        const cmp = { EQ: "==", NEQ: "!=", LT: "<", LTE: "<=", GT: ">", GTE: ">=" }[b.getFieldValue("OP") as string];
        return { cmp, a: value(b, "A", "左邊"), b: value(b, "B", "右邊") };
      }
      case "logic_operation":
        return { logic: b.getFieldValue("OP") === "AND" ? "and" : "or", a: value(b, "A", "左邊"), b: value(b, "B", "右邊") };
      case "logic_negate": return { not: value(b, "BOOL", "條件") };
      case "text_join": {
        const parts = [];
        for (let i = 0; b.getInput(`ADD${i}`); i++) {
          const part = b.getInputTargetBlock(`ADD${i}`);
          if (part) parts.push(expr(part));
        }
        return { join: parts };
      }
      default: return fail(b, `這個積木（${b.type}）不能當數值用`);
    }
  };

  const statements = (first: Blockly.Block | null): unknown[] => {
    const body: unknown[] = [];
    for (let b = first; b; b = b.getNextBlock()) {
      if (b.isEnabled()) body.push(...statement(b));
    }
    return body;
  };

  const statement = (b: Blockly.Block): unknown[] => {
    const id = b.id;
    const motion = b.getField("MOTION") ? b.getFieldValue("MOTION") : undefined;
    switch (b.type) {
      case "armops_move_pose":
        return [{ id, op: "move_pose", motion, x: value(b, "X", "X"), y: value(b, "Y", "Y"), z: value(b, "Z", "Z"),
          roll: value(b, "ROLL", "R"), pitch: value(b, "PITCH", "P"), yaw: value(b, "YAW", "Y") }];
      case "armops_move_position":
        return [{ id, op: "move_position", motion, x: value(b, "X", "X"), y: value(b, "Y", "Y"), z: value(b, "Z", "Z") }];
      case "armops_move_relative":
        return [{ id, op: "move_relative", motion, dx: value(b, "DX", "ΔX"), dy: value(b, "DY", "ΔY"), dz: value(b, "DZ", "ΔZ") }];
      case "armops_move_saved_pose": {
        const poseId = Number(b.getFieldValue("POSE"));
        if (poseId < 0) { fail(b, "請先在手臂頁存一個姿態"); return []; }
        return [{ id, op: "move_saved_pose", poseId, target: b.getFieldValue("TARGET") ?? "joints", motion }];
      }
      case "armops_move_joints": {
        const values = String(b.getFieldValue("JOINTS")).split(/[,，\s]+/).filter(Boolean).map(Number);
        if (!values.length || values.some((v) => !Number.isFinite(v))) { fail(b, "關節角要是用逗號分開的數字"); return []; }
        return [{ id, op: "move_joints", motion, joints: values.map((v) => ({ num: v })) }];
      }
      case "armops_move_home": return [{ id, op: "move_home", motion }];
      case "armops_set_speed": return [{ id, op: "set_speed", percent: value(b, "PERCENT", "速度") }];
      case "armops_set_tool": return [{ id, op: "set_tool", state: b.getFieldValue("STATE") }];
      case "armops_wait": return [{ id, op: "wait", seconds: value(b, "SECONDS", "秒數") }];
      case "armops_log": return [{ id, op: "log", message: value(b, "MESSAGE", "訊息") }];
      case "variables_set": return [{ id, op: "set_var", name: variableName(b), value: value(b, "VALUE", "值") }];
      case "math_change": return [{ id, op: "change_var", name: variableName(b), by: value(b, "DELTA", "增加量") }];
      case "controls_repeat_ext":
        return [{ id, op: "repeat", times: value(b, "TIMES", "次數"), body: statements(b.getInputTargetBlock("DO")) }];
      case "controls_for":
        return [{ id, op: "for_range", name: variableName(b), from: value(b, "FROM", "從"), to: value(b, "TO", "到"),
          by: value(b, "BY", "間隔"), body: statements(b.getInputTargetBlock("DO")) }];
      case "controls_if": {
        // if / else if ... / else  ->  nested ifs
        const branches: { cond: unknown; then: unknown[] }[] = [];
        for (let i = 0; b.getInput(`IF${i}`); i++) {
          branches.push({ cond: value(b, `IF${i}`, "條件"), then: statements(b.getInputTargetBlock(`DO${i}`)) });
        }
        let otherwise: unknown[] = b.getInput("ELSE") ? statements(b.getInputTargetBlock("ELSE")) : [];
        for (let i = branches.length - 1; i >= 0; i--) {
          otherwise = [{ id: i === 0 ? id : `${id}${BRANCH_SEPARATOR}${i}`, op: "if", cond: branches[i].cond, then: branches[i].then, else: otherwise }];
        }
        return otherwise;
      }
      case "armops_start": fail(b, "只能有一個「程式開始」積木"); return [];
      default: fail(b, `這個積木（${b.type}）不能放在程式裡`); return [];
    }
  };

  const body = statements(starts[0].getNextBlock());
  if (!body.length && !errors.length) errors.push({ blockId: starts[0].id, message: "「程式開始」下面還沒有積木" });
  return { program: { body }, errors };
}
