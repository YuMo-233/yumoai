/**
 * yumoai 的对外 API 面。
 *
 * <h2>两面墙</h2>
 *
 * <p><b>公开面（外部模组可以依赖）</b>：</p>
 * <ul>
 *   <li>本包 {@code com.yumo233.yumoai.api.*}：{@link ApiTool}、{@link ApiToolReply}、
 *       {@link ApiPlan}、{@link ApiPlanListener}；</li>
 *   <li>根包里的 {@code YumoAi}、{@code ChatTurn}、{@code ChatCallbacks}、{@code ContextSource}、
 *       {@code PhotoAim}。</li>
 * </ul>
 * <p>以上内容的签名一旦发布就当作契约，改动要按兼容性来。</p>
 *
 * <p><b>内部面（外部不许依赖，随时可能改）</b>：
 * {@code ui}、{@code core}、{@code client}、{@code net}、{@code plan}、{@code server}、{@code tool}。
 * 这些是实现细节，外部模组直接从公开面走，不要伸手进来。</p>
 *
 * <p>工具与计划那两块的老类型（{@code tool.AiTool}、{@code tool.ToolReply}、
 * {@code plan.AiPlan}、{@code plan.PlanListener}）已标 {@code @Deprecated}，
 * 只为兼容老 addon 保留；新代码一律用本包里的 {@link ApiTool}、{@link ApiToolReply}、
 * {@link ApiPlan}、{@link ApiPlanListener}。</p>
 */
package com.yumo233.yumoai.api;
