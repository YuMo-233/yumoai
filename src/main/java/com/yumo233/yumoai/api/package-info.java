/**
 * yumoai 的对外 API 面。
 *
 * <h2>两面墙</h2>
 *
 * <p><b>公开面（外部模组可以依赖）</b>：</p>
 * <ul>
 *   <li>本包 {@code com.yumo233.yumoai.api.*}：{@link ApiTool}、{@link ApiToolReply}、
 *       {@link ApiPlan}、{@link ApiPlanListener}、{@link ApiToolObserver}；</li>
 *   <li>根包里的 {@code YumoAi}、{@code ChatTurn}、{@code ChatCallbacks}、{@code ContextSource}、
 *       {@code PhotoAim}。</li>
 * </ul>
 * <p>以上内容就是契约：对外只有这一套类型，没有并存的旧类型。</p>
 *
 * <p><b>内部面（外部不许依赖，随时可能改）</b>：
 * {@code ui}、{@code core}、{@code client}、{@code net}、{@code plan}、{@code server}、{@code tool}。
 * 其中 {@code tool}、{@code plan} 是内部实现，不含对外类型；外部模组直接从本包走，不要伸手进来。</p>
 */
package com.yumo233.yumoai.api;
