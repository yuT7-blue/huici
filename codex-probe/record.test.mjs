import assert from "node:assert/strict";
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { readDesktopTurn } from "./desktop-turn.mjs";
import { readObservations, recordHook } from "./record.mjs";

test("retains independent, private observations for concurrent Codex turns", () => {
  const directory = mkdtempSync(join(tmpdir(), "huici-hooks-"));
  try {
    const cwd = "D:/same-project";
    const record = (session_id, turn_id, hook_event_name, fields = {}) =>
      recordHook({ cwd, session_id, turn_id, hook_event_name, ...fields }, directory);

    assert.deepEqual(readObservations(join(directory, "empty")), { turns: [], missingIds: {} });
    record("session-a", "turn-a", "UserPromptSubmit", { prompt: "private prompt" });
    record("session-b", "turn-b", "UserPromptSubmit");
    record("session-a", "turn-a", "PermissionRequest", { tool_input: { command: "private tool input" } });
    record("session-a", "turn-a", "Stop", { last_assistant_message: "private reply" });
    const { turns: concurrent } = readObservations(directory);
    assert.equal(concurrent.length, 2);
    assert.equal(concurrent.filter(turn => turn.observed.Stop).length, 1);
    assert.equal(concurrent.filter(turn => turn.observed.PermissionRequest).length, 1);

    record("session-b", "turn-b", "Interrupt");
    record("session-a", "turn-a", "Stop");
    record("session-a", "turn-c", "Interrupt");
    record("session-a", "turn-c", "UserPromptSubmit");
    record("session-a", "", "Interrupt");
    const { turns, missingIds } = readObservations(directory);
    assert.equal(turns.length, 3);
    assert.equal(turns.filter(turn => turn.observed.Stop).length, 1);
    assert.equal(turns.filter(turn => turn.observed.Interrupt).length, 2);
    assert.ok(turns.every(turn => turn.observed.UserPromptSubmit));
    assert.equal(turns.filter(turn => turn.hasPrompt).length, 1);
    assert.deepEqual(missingIds, { Interrupt: 1 });
    for (const file of readdirSync(directory)) {
      const raw = readFileSync(join(directory, file), "utf8");
      assert.doesNotMatch(raw, /private|session-a|same-project|turn-a/);
    }
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
});

test("Desktop skips injected AGENTS instructions but keeps the first real request", async (t) => {
  const directory = mkdtempSync(join(tmpdir(), "huici-request-"));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const file = join(directory, "session.jsonl");
  const message = (...parts) => ({ type: "response_item", payload: {
    type: "message", role: "user", content: parts.map(text => ({ type: "input_text", text })),
  } });
  const header = [
    { type: "session_meta", payload: { originator: "Codex Desktop", id: "desktop" } },
    { type: "event_msg", payload: { type: "task_started", turn_id: "current" } },
  ];
  const instructions = "# AGENTS.md instructions\n\n<INSTRUCTIONS>不要修改文件</INSTRUCTIONS>";
  const environment = "<environment_context>project</environment_context>";
  const prompt = "排查安卓重复提醒的原因";
  const read = async (...messages) => {
    writeFileSync(file, [...header, ...messages].map(row => JSON.stringify(row)).join("\n"));
    return (await readDesktopTurn(file, { includeTask: true })).latest;
  };
  const turn = await read(message(instructions, environment), message(prompt), message("稍后补充"));
  assert.equal(turn.task, prompt);
  assert.equal(turn.title, prompt);
  assert.equal(turn.checkpoints, undefined);
  assert.equal((await read(message(instructions, environment, prompt))).task, prompt);
  assert.equal((await read(message(instructions, environment))).task, undefined);
  assert.equal((await read(message("# AGENTS.md 使用说明"))).task, "# AGENTS.md 使用说明");
  const answer = delivery => ({ type: "event_msg", payload: {
    type: "item_completed", turn_id: "current", item: { type: "AgentMessage", phase: "final_answer", delivery },
  } });
  assert.equal((await read(message(prompt), answer("async"))).phase, "running");
  assert.equal((await read(message(prompt), answer("async"), answer())).phase, "ready");
});

test("phone skips vague instructions and personal or financial details without hiding the desktop request", async t => {
  const directory = mkdtempSync(join(tmpdir(), "huici-titles-"));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const file = join(directory, "session.jsonl");
  const read = async text => {
    const rows = [
      { type: "session_meta", payload: { originator: "Codex Desktop", id: "fixture" } },
      { type: "event_msg", payload: { type: "task_started", turn_id: "one" } },
      { type: "response_item", payload: { type: "message", role: "user", content: [{ type: "input_text", text }] } },
    ];
    writeFileSync(file, rows.map(row => JSON.stringify(row)).join("\n"));
    return (await readDesktopTurn(file, { includeTask: true })).latest;
  };
  for (const text of [
    "帮我修一下", "你继续做吧", "请帮我看看这个问题", "按刚才的方案继续", "帮我优化一下吧。",
    "请继续下一步", "把这个改一下", "帮我解决这个问题吧", "请按之前的建议做",
    "请联系客户 13800000000", "联系测试客户 １３８ ００００ ００００", "核对 010-12345678",
    "整理甲方报价 8000 元", "核对采购 ¥8,000", "请更新合同金额为8万", "把资料发给 alice@example.com",
    "请核对验证码 456123", "修复账号登录，密码见下文", "整理客户身份证号码",
  ]) {
    const turn = await read(text);
    assert.equal(turn.task, text);
    assert.equal(turn.title, undefined, text);
  }
  for (const text of ["修复安卓重复提醒", "比较方案 A 和 B 的成本", "整理 8 条测试用例", "审查跨端提醒，补回归测试"]) {
    assert.equal((await read(text)).title, text);
  }
  const unsafeCount = await read("排查安卓提醒\n请写 13800000000 个测试场景");
  assert.doesNotMatch(JSON.stringify(unsafeCount.checkpoints ?? []), /13800000000/);
});

test("reads the active desktop turn while ignoring late events from an old turn", async () => {
  const directory = mkdtempSync(join(tmpdir(), "huici-desktop-turn-"));
  try {
    const filename = join(directory, "session.jsonl");
    const desktop = { type: "session_meta", payload: { originator: "Codex Desktop", id: "desktop-session" } };
    const event = (type, turn_id, timestamp) => ({
      type: "event_msg",
      timestamp,
      payload: { type, turn_id, last_agent_message: "private reply" },
    });
    const events = [
      desktop,
      event("task_started", "old", "1"),
      event("task_started", "current", "2"),
      { type: "response_item", payload: { type: "message", role: "user", content: [
        { type: "input_text", text: "<environment_context>private metadata</environment_context>" },
      ] } },
      { type: "response_item", payload: { type: "message", role: "user", content: [
        { type: "input_text", text: "核对安卓打开微信后提醒的时机" },
      ] } },
      event("task_complete", "old", "3"),
    ];
    const save = () => writeFileSync(filename, events.map(row => JSON.stringify(row)).join("\n") + '\n{"partial":');
    save();
    assert.deepEqual(await readDesktopTurn(filename), {
      observedTurns: 2, latest: { phase: "running", startedAt: "2" }, ended: 1, interrupted: 0,
    });
    assert.equal((await readDesktopTurn(filename, { includeTask: true })).latest.task,
                 "核对安卓打开微信后提醒的时机");
    assert.equal((await readDesktopTurn(filename, { includeTask: true })).latest.title,
                 "核对安卓打开微信后提醒的时机");
    assert.match((await readDesktopTurn(filename, { includeTask: true })).latest.round, /^[a-f\d]{64}$/);
    assert.equal((await readDesktopTurn(filename, { includeTask: true })).latest.checkpoints,
                 undefined);

    events[4].payload.content[0].text = "帮我列出回此安卓端的 8 个测试场景，每个写出操作步骤和预期结果，不修改文件";
    save();
    assert.deepEqual((await readDesktopTurn(filename, { includeTask: true })).latest.checkpoints, [
      "8 个场景都写清操作步骤和预期结果",
      "关闭解锁提醒后，能接着使用原来的页面",
      "手机断网或电脑任务结束后，还会不会出现旧提醒",
      "文件保持原样",
    ]);
    events[4].payload.content[0].text = "检查回此跨端同步\n```text\nprivate detail\n```";
    save();
    assert.equal((await readDesktopTurn(filename, { includeTask: true })).latest.title, "检查回此跨端同步");
    const hooksDirectory = join(directory, "hooks");
    const permission = turn_id => recordHook({
      session_id: "desktop-session", turn_id, hook_event_name: "PermissionRequest",
    }, hooksDirectory);
    const options = { includeTask: true, useHooks: true, hooksDirectory };
    permission("old");
    assert.equal((await readDesktopTurn(filename, options)).latest.phase, "running");
    permission("current");
    assert.equal((await readDesktopTurn(filename, options)).latest.phase, "approval");
    events.push({ type: "response_item", timestamp: new Date(Date.now() + 1000).toISOString(), payload: {
      type: "message", role: "assistant", phase: "commentary",
    } });
    save();
    assert.equal((await readDesktopTurn(filename, options)).latest.phase, "running");
    events[4].payload.content[0].text = "测试 token: private detail";
    save();
    assert.equal((await readDesktopTurn(filename, { includeTask: true })).latest.title, undefined);
    events.push({ type: "response_item", timestamp: "4", payload: {
      type: "message", role: "assistant", phase: "final_answer",
    } });
    save();
    assert.deepEqual((await readDesktopTurn(filename, { includeTask: true })).latest,
                     { phase: "ready", startedAt: "2", endedAt: "4" });
    events.push(event("turn_aborted", "current", "5"), event("task_complete", "current", "6"));
    save();
    assert.deepEqual(await readDesktopTurn(filename, { includeTask: true }), {
      observedTurns: 2, latest: { phase: "interrupted", startedAt: "2", endedAt: "5" },
      ended: 1, interrupted: 1,
    });
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
});
