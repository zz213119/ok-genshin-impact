package com.okgi.gi.vision

/**
 * 旧模板名 → 新模板名的映射。
 *
 * 旧模板集（69 个）裁自 PC 3840x2160 截图，实测在手机 2800x1260 上命中率仅 4.8%，
 * 已全部废弃。新模板集（26 个）裁自真机原生帧，交叉验证 self/off 裕度全部通过。
 *
 * 任务代码里引用的旧名字通过本表解析到新模板；映射不到的返回 null，
 * 调用方据此跳过该步骤而不是崩溃。
 */
object TemplateAlias {

    private val map: Map<String, String> = mapOf(
        // 顶部常驻 HUD
        "top_right_book" to "paimon_ar_label",
        "box_top_right_battle_pass" to "paimon_ar_label",
        "box_mail" to "mail_title",
        "chat_3_dots" to "paimon_uid",

        // 树脂 / 体力
        "box_resin_left" to "advent_resin_cost",
        "dungeon_use_stamina" to "advent_resin_cost",
        "dungeon_use_double" to "advent_resin_cost",

        // 领取 / 确认
        "claim_all" to "advent_commission_reward",
        "battle_pass_claim_all" to "advent_commission_reward",
        "btn_ok" to "settle_achieved",
        "dispatch_again" to "settle_achieved",

        // 地图
        "map_option_waypoint" to "map_anchor_type",
        "btn_teleport" to "map_anchor_name",
        "map_close" to "map_anchor_desc",

        // 每日
        "pick_daily_reward" to "advent_weekly_progress",
        "pick_daily_expedition" to "advent_region_pick",

        // 秘境
        "dungeon_exit" to "settle_success",
        "dungeon_rechallenge" to "settle_achieved",

        // 对话 / 黑屏
        "dialog_black_screen" to "combat_challenge_hint",

        // 采集（新模板集中无对应物，返回 null 由调用方跳过）
        "pick_up_b_gear" to null,
        "pick_w_butterfly" to null,
        "pick_w_chest" to null,
        "pick_w_m_glass" to null
    ).filterValues { it != null }.mapValues { it.value!! }

    /** 解析模板名；未映射且不存在于模板库时返回 null */
    fun resolve(name: String): String? {
        if (map.containsKey(name)) return map[name]
        return if (TemplateLibrary.get(name) != null) name else null
    }

    /** 批量解析，过滤掉无法解析的 */
    fun resolveAll(names: List<String>): List<String> =
        names.mapNotNull { resolve(it) }.distinct()

    fun has(name: String): Boolean = resolve(name) != null

    fun mappedNames(): Set<String> = map.keys
}
