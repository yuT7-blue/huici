import { createHash } from "node:crypto";
import { createReadStream } from "node:fs";
import { createInterface } from "node:readline";
import { readObservations } from "./record.mjs";

const progressItems = new Set(["Reasoning", "CommandExecution", "FileChange", "ImageView"]);

function waitingCheckpoints(text) {
  const checkpoints = [];
  const testCount = text.match(/(?<![0-9一二三四五六七八九十两])([0-9]{1,3}|[一二三四五六七八九十两]{1,3})\s*(?:个|条|项)?\s*测试(?:场景|用例)/)?.[1];
  const hasExpectedSteps = /操作步骤/.test(text) && /预期结果/.test(text);
  if (testCount && hasExpectedSteps) {
    checkpoints.push(`${testCount} 个场景都写清操作步骤和预期结果`);
  } else if (testCount) {
    checkpoints.push(`场景数量达到 ${testCount} 个`);
  } else if (hasExpectedSteps) {
    checkpoints.push("每项都能按步骤操作，并看出是否符合预期");
  }
  if (/回此/.test(text) && /安卓|Android/i.test(text) && /测试(?:场景|用例)/.test(text)) {
    checkpoints.push("关闭解锁提醒后，能接着使用原来的页面");
    checkpoints.push("手机断网或电脑任务结束后，还会不会出现旧提醒");
  }
  if (/不(?:要)?(?:修改|改动)(?:任何)?文件/.test(text)) {
    checkpoints.push("文件保持原样");
  }
  return checkpoints;
}

function requestText(part) {
  if (part?.type !== "input_text" || typeof part.text !== "string") return false;
  const text = part.text.trim();
  return text && !/^# AGENTS\.md instructions[^\r\n]*\s+<INSTRUCTIONS>/i.test(text) &&
    !/^<(environment_context|permissions instructions|collaboration_mode|skills_instructions|send_user_message_question_reply|user_instructions)([\s>])/i.test(text);
}

function phoneTitle(request) {
  const original = request.split(/\r?\n/).find(line => line.trim())?.replace(/\p{Cf}/gu, "");
  const firstLine = original?.normalize("NFKC");
  if (!firstLine || /^\s*(?:[<{\[>#`]|[$&]\s)/.test(firstLine) ||
      /https?:\/\/|[a-z]:\\|[/\\](?:users|home)[/\\]|@\S+\.\S+|`|(?:token|password|secret|api[_ -]?key)\s*[:=]|密码|密钥/i.test(firstLine) ||
      /手机号码?|电话号码|身份证|银行卡|验证码|报价|合同金额|薪资|工资|(?:\d[\s().+-]*){7}|[¥$€£]\s*\d|\d\s*(?:[万亿千百]?元|人民币|美元|USD|CNY)/i.test(firstLine)) {
    return undefined;
  }
  const title = original.split(/[。！？!?]/, 1)[0].trim().replace(/\s+/g, " ");
  const subject = title.replace(/^(?:请|麻烦|你|帮我|给我|再|继续|先|把|下一步|按(?:刚才|之前|上面)的(?:方案|建议)|解决|处理|修改|修复|修|改|优化|检查|看看|看|做|一下|这个|那个|问题|吧|了|啊|好的|同意|可以|开始|[，, ])+/u, "");
  if (Array.from(title).length < 5 || !/[\p{L}\p{N}]/u.test(subject)) {
    return undefined;
  }
  return Array.from(title).slice(0, 48).join("");
}

function roundId(sessionId, turnId) {
  return createHash("sha256").update(JSON.stringify([sessionId, turnId])).digest("hex");
}

function closeTurn(turn, phase, endedAt) {
  turn.phase = phase;
  turn.endedAt = endedAt;
  delete turn.task;
  delete turn.title;
  delete turn.checkpoints;
  delete turn.round;
  delete turn.progressAtMs;
}

export async function readDesktopTurn(filename, { includeTask = false, useHooks = false, hooksDirectory } = {}) {
  const stream = createReadStream(filename, { encoding: "utf8" });
  const lines = createInterface({ input: stream, crlfDelay: Infinity });
  const turns = new Map();
  let isDesktop = false;
  let sessionIds = [];
  let latestId;
  let modelProgress = 0;
  let latest;
  try {
    for await (const line of lines) {
      let row;
      try {
        row = JSON.parse(line);
      } catch {
        // Codex may still be writing the last line.
        continue;
      }
      if (row?.type === "session_meta") {
        isDesktop = row.payload?.originator === "Codex Desktop";
        sessionIds = [...new Set([row.payload?.id, row.payload?.session_id].filter(Boolean))];
      }
      if (row?.type === "response_item" && row.payload?.turn_id && row.payload.turn_id !== latestId) continue;
      if (includeTask && latest?.phase === "running" && latest.task === undefined &&
          row?.type === "response_item" && row.payload?.type === "message" && row.payload.role === "user") {
        const text = row.payload.content?.find(requestText)?.text.trim();
        if (text) {
          const normalized = text.replace(/\s+/g, " ");
          latest.task = Array.from(normalized).slice(0, 100).join("");
          const title = phoneTitle(text);
          if (title) latest.title = title;
          const checkpoints = waitingCheckpoints(normalized);
          if (checkpoints.length) latest.checkpoints = checkpoints;
        }
      }
      if (latest?.phase === "running" && row?.type === "response_item" &&
          row.payload?.type === "message" && row.payload.role === "assistant" &&
          row.payload.phase === "final_answer" && row.payload.delivery !== "async") {
        closeTurn(latest, "ready", row.timestamp);
      }
      if (latest?.phase === "running" && row?.type === "response_item" &&
          (row.payload?.type === "reasoning" ||
           (row.payload?.type === "message" && row.payload.role === "assistant" && row.payload.phase === "commentary"))) {
        modelProgress = Math.max(modelProgress, Date.parse(row.timestamp) || 0);
      }
      if (row?.type !== "event_msg") continue;
      const { type, turn_id: id } = row.payload ?? {};
      if (typeof id !== "string" || !id) continue;
      if (type === "task_started" && !turns.has(id)) {
        latest = { phase: "running", startedAt: row.timestamp };
        latestId = id;
        modelProgress = 0;
        if (includeTask && sessionIds.length) latest.round = roundId(sessionIds[0], id);
        turns.set(id, latest);
      } else if (type === "item_completed" && id === latestId && latest?.phase === "running") {
        const item = row.payload.item;
        if (item?.type === "AgentMessage" && item.phase === "final_answer" && item.delivery !== "async") {
          closeTurn(latest, "ready", row.timestamp);
        } else if (progressItems.has(item?.type) || (item?.type === "AgentMessage" && item.phase === "commentary")) {
          const at = Date.parse(row.timestamp);
          if (at >= Date.parse(latest.startedAt) && at <= Date.now()) {
            latest.progressAtMs = Math.max(latest.progressAtMs ?? 0, at);
          }
        }
      } else if (type === "task_complete" || type === "turn_aborted") {
        const turn = turns.get(id);
        if (!turn) continue;
        if (["running", "ready"].includes(turn.phase) || type === "turn_aborted") {
          closeTurn(turn, type === "turn_aborted" ? "interrupted" : "ended", row.timestamp);
        }
      }
    }
  } finally {
    lines.close();
    stream.destroy();
  }
  if (!isDesktop) throw new Error("这个文件缺少 Codex Desktop 会话标记。");
  if (useHooks && latest?.phase === "running") {
    const aliases = sessionIds.map(sessionId => roundId(sessionId, latestId));
    const observed = readObservations(hooksDirectory, { latest: true }).turns
      .find(turn => aliases.includes(turn.turn))?.observed;
    if (observed?.Interrupt) closeTurn(latest, "interrupted", new Date(observed.Interrupt).toISOString());
    else if (observed?.Stop) closeTurn(latest, "ended", new Date(observed.Stop).toISOString());
    else if (observed?.PermissionRequest > modelProgress) {
      closeTurn(latest, "approval", new Date(observed.PermissionRequest).toISOString());
    }
  }
  const observations = [...turns.values()];
  return {
    observedTurns: observations.length,
    latest: observations.at(-1) ?? null,
    ended: observations.filter(turn => turn.phase === "ended").length,
    interrupted: observations.filter(turn => turn.phase === "interrupted").length,
  };
}

if (import.meta.main) {
  const filename = process.argv[2];
  if (!filename) {
    console.error("请传入一个指定的 Codex Desktop 会话记录路径。");
    process.exitCode = 1;
  } else {
    try {
      console.log(JSON.stringify(await readDesktopTurn(filename, {
        includeTask: process.argv[3] === "--task",
        useHooks: process.argv.includes("--hooks"),
      }), null, 2));
    } catch {
      console.error("无法读取该 Codex Desktop 会话记录。");
      process.exitCode = 1;
    }
  }
}
