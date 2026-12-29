package com.rtsforeman.legacy.external;

import com.google.gson.JsonObject;

/**
 * 外部「合成树」工具层（{@code autobuild_tree_* / autobuild_pattern_*}）依赖的端口。
 *
 * <p>JSON 是页面契约；端口方法只收发 Gson 的 {@link JsonObject}，**不出现任何 RTS 类型**
 * （ProductionQueue / ProductionPlanner / RecipeStep / WorldStation / Minecraft …）。
 * 工具层（AutoBuildTools）只做参数收集与调用；真正的 RTS 交互全部在
 * {@link RtsCraftTreeAdapter} 里。以后脱离 RTS 时替换该适配器即可，页面与 JSON 不变。</p>
 *
 * <p>全部方法都必须在 Minecraft 客户端线程调用（现有 {@code executeOnClientThread} 已保证）。
 * 成功返回 {@code {"ok":true,...}}；失败返回 {@code {"ok":false,"error":"CODE","message":"..."}}。
 * 会改状态的成功结果附带新的 {@code revision}。</p>
 */
public interface CraftTreePort {
    /** {@code {entryId?,request?,rescan?,maxNodes?,knownRevision?}} → 队列条目 + 选中条目的树。 */
    JsonObject status(JsonObject args);

    /** {@code {entryId}|{index}} → 设队列选中项并请求重算预览。 */
    JsonObject select(JsonObject args);

    /** {@code {entryId?,rescan?=true}} → 请求重新规划队列（默认重扫站点）。 */
    JsonObject replan(JsonObject args);

    /** {@code {entryId?,path?,item?,mode:"all"|"feasible",processKind?,processMap?}} → 配方候选。 */
    JsonObject recipeChoices(JsonObject args);

    /** {@code {entryId,item,pin,save:"order"|"favorite"|"pattern"}} → 按保存模式选用配方（pin=null 撤销本单选择）。 */
    JsonObject pickRecipe(JsonObject args);

    /** {@code {entryId,manual}} → 切换逐层手选（manual tree）并重算。 */
    JsonObject setManualTree(JsonObject args);

    /** {@code {entryId}} → 开始生产该队列条目。 */
    JsonObject startEntry(JsonObject args);

    /** {@code {entryId,path?,item?,pin?}} → 禁用当前/指定配方（世界级）。 */
    JsonObject disableRecipe(JsonObject args);

    /** {@code {signature}} → 恢复被禁用的配方。 */
    JsonObject restoreRecipe(JsonObject args);

    /** {@code {entryId}} → 「生成样板」弹窗的草稿行。 */
    JsonObject patternDraft(JsonObject args);

    /** {@code {entryId,rows:[{itemKey,pin,target:"pattern"|"favorite"|"skip"}]}} → 批量保存样板/收藏。 */
    JsonObject savePatterns(JsonObject args);

    /** {@code {}} → 现有样板、收藏、已禁用配方的列表。 */
    JsonObject listPatterns(JsonObject args);

    /** {@code {itemKey,kind:"pattern"|"favorite"}} → 删除样板或取消收藏。 */
    JsonObject deletePattern(JsonObject args);

    /** {@code {itemKey|registryId+meta|query,count,manual?,pin?}} → 新建/累加一个队列条目。 */
    JsonObject addQueueEntry(JsonObject args);

    /** {@code {entryId}} → 删除队列条目。 */
    JsonObject removeQueueEntry(JsonObject args);

    /** {@code {entryId,count}} → 设置队列条目数量。 */
    JsonObject setQueueCount(JsonObject args);

    /** {@code {}} → 清空生产队列。 */
    JsonObject clearQueue(JsonObject args);
}
