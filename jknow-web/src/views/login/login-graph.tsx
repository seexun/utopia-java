/* 登录页左下的图谱纹样：把默认登录图标（V0128 起种在 site_branding 表里）那张「中心枢纽 + 卫星节点 + 连线」
   放大成一条横向网络。数据是写死的字面量（login-graph-data.ts），这里只画——内联 SVG，
   不加载任何图形库。颜色与动效的样式在 index.vue 里（页面级变量，深浅色各一套）。 */
import { defineComponent } from "vue";
import { GRAPH_EDGES, GRAPH_HEIGHT, GRAPH_NODES, GRAPH_WIDTH } from "./login-graph-data";

const LINE_CLASS = ["is-solid", "is-faint", "is-dashed", "is-flow"];

export const LoginGraph = defineComponent({
  name: "LoginGraph",
  setup() {
    return () => (
      <svg
        class="login-graph"
        viewBox={`0 0 ${GRAPH_WIDTH} ${GRAPH_HEIGHT}`}
        preserveAspectRatio="xMinYMax meet"
        aria-hidden="true"
        data-testid="login-graph"
      >
        <defs>
          {/* 两端渐隐：纹样融进底色，不在栏边生硬截断 */}
          <linearGradient id="login-graph-fade" x1="0" y1="0" x2="1" y2="0">
            <stop offset="0" stop-color="#fff" stop-opacity="0" />
            <stop offset="0.07" stop-color="#fff" stop-opacity="1" />
            <stop offset="0.93" stop-color="#fff" stop-opacity="1" />
            <stop offset="1" stop-color="#fff" stop-opacity="0" />
          </linearGradient>
          <mask id="login-graph-mask">
            <rect x="0" y="0" width={GRAPH_WIDTH} height={GRAPH_HEIGHT} fill="url(#login-graph-fade)" />
          </mask>
        </defs>
        <g mask="url(#login-graph-mask)">
          {GRAPH_EDGES.map(([from, to, kind]) => {
            const a = GRAPH_NODES[from];
            const b = GRAPH_NODES[to];
            return (
              <line
                key={`${from}-${to}`}
                class={`login-graph-edge ${LINE_CLASS[kind]}`}
                x1={a[0]}
                y1={a[1]}
                x2={b[0]}
                y2={b[1]}
              />
            );
          })}
          {GRAPH_NODES.map(([x, y, r, tone], i) => (
            <g key={i} class="login-graph-node-group">
              {tone === "hub" && (
                <circle class="login-graph-pulse" cx={x} cy={y} r={r} style={{ animationDelay: `${i * 0.8}s` }} />
              )}
              <circle
                class={`login-graph-node is-${tone} ${r >= 7 ? "is-mid" : "is-dot"}`}
                cx={x}
                cy={y}
                r={r}
              />
              {tone === "hub" && <circle class="login-graph-core" cx={x} cy={y} r={Math.round(r * 0.34 * 10) / 10} />}
            </g>
          ))}
        </g>
      </svg>
    );
  }
});
