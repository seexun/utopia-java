// 一条通知用的事件流：断线恢复时补刷，页面藏起来一阵后把连接让出来（#1028）。
//
// 浏览器给同一个源的 HTTP/1.1 连接只有六条，事件流一条占一条、占着不放。从前每个标签页
// 开两条通知流（当前库的事件、告警），正在生成的回答再占一条：两个标签页就把六条占满，
// Stop 这样的普通请求排在后面发不出去；三个空闲的标签页也一样。所以一页只开一条通知流
// （库事件那条顺带送告警，见 `useKbEvents`），藏起来超过 `HIDDEN_RELEASE_MS` 的页把它
// 让出来，回到前台再连上。
//
// 事件没有回放：断线期间、让出期间的变化都收不到，所以重新连上时调一次 `onRecover` 补刷。
// 首次正常连接不补刷，页面自己的读取已经是新的。
//
// jknow 收尾冲刺 T1：EventSource 不能带 Authorization 头，过不了若依鉴权——改 fetch
// 流式读（与 api.ts 两条对话流同一套读法：eventsource-parser 逐帧解析，后端线上是
// `event:<kind>`+`data:{...}`、15s 一条 `:keep-alive` 注释）。EventSource 自带的断线
// 自动重连以退避重连近似（默认 3s，规范 `retry:` 帧可改写）；「响应 200 且 body
// 就绪」即旧 open 事件的对等物——重连成功照旧补刷，流断/连不上即旧 error 事件的
// 对等物——漏事件打标。回调契约不变：事件名分发到 handlers 表，重连补刷调
// onRecover，消费方零动。

import { createParser } from "eventsource-parser";
import { bearerHeaders } from "./api";

/** 页面藏起来多久之后让出连接。短暂切走再回来不断流，也就不用补刷 */
export const HIDDEN_RELEASE_MS = 30_000;

/** 断线后多久重连：EventSource 的浏览器默认量级（后端心跳 15s、不发 retry: 字段；
 *  规范的 `retry:` 帧可改写——与 EventSource 同语义） */
export const RECONNECT_MS = 3_000;

/** 空流退避顶：开了就断、一帧没见过的流（/alerts/events 在实播前是占位空流）
 *  不配按 3s 一锤无限重连——重连一次就补刷一次角标，那是把轮询做成洪水。
 *  连续空流按 2 的幂退到这个顶（量级与角标自带的 120s 轮询兜底看齐）；
 *  只要吐过一帧就回到正常重连节奏 */
export const EMPTY_STREAM_MAX_MS = 120_000;

export function subscribeEvents(
  url: string,
  handlers: Record<string, () => void>,
  onRecover: () => void,
): () => void {
  const page = typeof document === "undefined" ? null : document;
  let controller: AbortController | null = null;
  let retry: ReturnType<typeof setTimeout> | null = null;
  let retryMs = RECONNECT_MS;
  let missed = false;
  let disposed = false;
  let release: ReturnType<typeof setTimeout> | null = null;
  // 这条连接吐过帧没有（心跳注释也算——那证明流是活的）；连同「连续几条连接
  // 一帧未见」一起，喂给下面的空流退避
  let sawFrame = false;
  let emptyStreak = 0;

  // 卸载之后迟到的帧一律不作数：旧连接的事件不能再去失效新页面的查询
  const dispatch = (type: string) => {
    if (!disposed) handlers[type]?.();
  };

  // 一条连接的完整一生：连上（=旧 open）→ 逐帧分发 → 断了择机重连。
  // controller 先占位再 await：open() 的重入闸靠它同步生效（对等旧 `if (source) return`）。
  const connect = async (): Promise<void> => {
    if (disposed || controller) return;
    const current = new AbortController();
    controller = current;
    sawFrame = false; // 每条连接单独看：上一条吐过帧不代表这一条不是空流
    // 连接生命周期里有没有走过「响应就绪」：网络错（没连上/中途断）不是空流，
    // 是断线——照常节奏重连，不进下面的空流退避
    let opened = false;
    let errored = false;
    try {
      // Bearer 头与 api.ts 全站 fetch 直连同源（bearerHeaders 未登录不带——同旧内联三元）
      const res = await fetch(url, {
        credentials: "include",
        headers: bearerHeaders(),
        signal: current.signal,
      });
      if (current.signal.aborted) return;
      if (!res.ok || !res.body) throw new Error(`SSE ${res.status}`);
      opened = true;
      // 连上了：断线期间漏掉的变化此刻补刷（首次正常连接 missed=false，不补——
      // 页面自己的读取已经是新的）
      if (missed) {
        missed = false;
        onRecover();
      }
      const parser = createParser({
        // 事件不带业务数据（data 是占位 JSON），按事件名分发；任何帧（含注释
        // 心跳）都证明这条流活着——空流退避由此归位
        onEvent: ({ event }) => {
          sawFrame = true;
          if (event) dispatch(event);
        },
        onComment: () => {
          sawFrame = true;
        },
        onRetry: (ms) => {
          retryMs = ms;
        },
      });
      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      for (;;) {
        const { done, value } = await reader.read();
        if (done || current.signal.aborted) break;
        parser.feed(decoder.decode(value, { stream: true }));
      }
    } catch {
      errored = true; /* 断线/中止——走到下面统一排程重连 */
    } finally {
      if (controller === current) controller = null;
    }
    if (disposed || current.signal.aborted) return;
    // 服务端结束或网络错（=旧 error 事件）：漏事件打标，按最近一次 retry: 退避重连。
    // 吐过帧的流、没连上的断线，都照常节奏；只有「连上了但一条流就干净收场、
    // 一帧未见」的空流（服务端占位/拒绝流式）按 2 的幂退避——不然重连即补刷，
    // 角标刷新被跑成 3s 一次的轮询洪水
    missed = true;
    let delay = retryMs;
    if (!opened || errored || sawFrame) {
      emptyStreak = 0;
    } else {
      emptyStreak += 1;
      delay = Math.min(retryMs * 2 ** (emptyStreak - 1), EMPTY_STREAM_MAX_MS);
    }
    retry = setTimeout(() => {
      retry = null;
      void connect();
    }, delay);
  };

  const open = () => void connect();
  const close = () => {
    if (retry !== null) {
      clearTimeout(retry);
      retry = null;
    }
    controller?.abort();
    controller = null;
  };
  const cancelRelease = () => {
    if (release === null) return;
    clearTimeout(release);
    release = null;
  };
  const onVisibility = () => {
    cancelRelease();
    if (page?.visibilityState !== "hidden") {
      open();
      return;
    }
    release = setTimeout(() => {
      release = null;
      // 连接着（controller）或掉线退避挂着（retry）都要让出：只清掉 retry 不放行的话，
      // 隐藏期间网络一恢复，退避到点会在藏起来的页面上重建连接并无限期持有（#1028）
      if (!controller && retry === null) return;
      close();
      missed = true;
    }, HIDDEN_RELEASE_MS);
  };

  page?.addEventListener("visibilitychange", onVisibility);
  if (page?.visibilityState === "hidden") missed = true;
  else open();

  return () => {
    disposed = true;
    page?.removeEventListener("visibilitychange", onVisibility);
    cancelRelease();
    close();
  };
}
