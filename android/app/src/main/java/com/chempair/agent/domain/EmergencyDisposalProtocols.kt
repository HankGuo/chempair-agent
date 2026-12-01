package com.chempair.agent.domain

/**
 * Deterministic offline first-minute emergency spill & exposure disposal directives
 * aligned with GB/T 16483 SDS Section 4/5/6 & EHS laboratory emergency response redlines.
 */
object EmergencyDisposalProtocols {

    private val FLUORIDE_CAS = setOf("7664-39-3", "21324-40-3", "1341-49-7")
    private val WATER_REACTIVE_CAS = setOf("7440-23-5", "7789-78-8", "7646-69-7", "16853-85-3")
    private val CYANIDE_AZIDE_CAS = setOf("143-33-9", "151-50-8", "26628-22-8")
    private val HYPOCHLORITE_CAS = setOf("7681-52-9", "7778-54-3")
    private val TMAH_CAS = "75-59-2"

    fun forPair(a: ChemicalRecord, b: ChemicalRecord, reactionOrHazard: String): String {
        val casSet = setOf(a.cas, b.cas)
        val groups = a.allGroups + b.allGroups

        return when {
            casSet.any { it in FLUORIDE_CAS } || reactionOrHazard.contains("HF") || reactionOrHazard.contains("氟化氢") ->
                "【涉氟特级急救】严禁仅冲水了事！皮肤溅染须立即脱除污染衣物、流动水冲洗15分钟并持续涂抹 2.5% 葡萄糖酸钙凝胶防低钙血症心脏骤停；泄漏用熟石灰/碳酸钙干粉覆盖，禁用硅砂！"

            TMAH_CAS in casSet ->
                "【半导体TMAH透皮急救】TMAH 具强神经节阻断致死性！污染皮肤须立即用敌腐特灵(Diphoterine)或大量流动水冲洗并紧急送医监测呼吸肌麻痹；隔离区内穿戴防化服与正压呼吸器。"

            casSet.any { it in WATER_REACTIVE_CAS } || "WATER_REACT" in groups ->
                "【禁水扑救红线】绝对禁止用水、泡沫或酸碱灭火器冲洗！须用干燥 D 类金属灭火粉、干砂或无水碳酸钠覆盖隔绝湿气，移除周边一切水剂与火源。"

            casSet.any { it in CYANIDE_AZIDE_CAS } || "CYANIDE" in groups ->
                "【剧毒气体紧急撤离】严禁酸液靠近！一旦接触产气(HCN/HN₃)，立即屏息撤离至上风向、锁闭门禁并启动事故强排风；仅限双人佩戴正压式空气呼吸器(SCBA)用碱性吸附垫处置。"

            casSet == setOf("7664-93-9", "7722-84-1") || reactionOrHazard.contains("食人鱼") ->
                "【食人鱼洗液防爆规程】严禁旋紧瓶盖或混入有机废液桶！须置于敞口透气防酸防爆通风橱内自然冷却彻底放气后，在冰浴缓释条件下专项无害化处置。"

            casSet.any { it in HYPOCHLORITE_CAS } || reactionOrHazard.contains("氯气") || reactionOrHazard.contains("氯胺") ->
                "【毒气防吸入处置】严禁继续注水冲刷搅拌！立即开启防爆排风并向上风向疏散，佩戴全面罩防毒面具（B型/E型综合滤毒罐），用硫代硫酸钠或碳酸钠干粉中和吸附。"

            "EXP" in groups || reactionOrHazard.contains("爆炸") ->
                "【防爆撤离规程】严禁剧烈搬动、摩擦或撞击容器！立即清空同室人员、切断非防爆电源，交由专业危化品排险人员湿润稳定后转移。"

            "FLAM_LIQ" in groups && "OXIDIZER" in groups ->
                "【防燃爆隔离】立即消除静电与热源，用惰性蛭石/防静电吸附棉围堵泄漏，切勿使用木屑/纸巾等可燃纤维擦拭强氧化剂！"

            else ->
                "【现场隔离处置】佩戴耐酸碱丁腈手套与防溅护目镜，立即将冲突容器分置独立二次防泄漏托盘（间隔≥物理分柜标准），复拍确认无混放后方可归档。"
        }
    }

    fun forSingleContainer(ruleType: String): String = when (ruleType) {
        "OVERFILL" -> "【防胀桶泄压】穿戴防溅面屏与耐腐手套，在通风橱/抽风口下用防静电虹吸泵分装至合规空桶（液位控制在 ≤75%），预留气相缓冲空间。"
        "CAP_OPEN" -> "【密闭与排气核查】确认桶内无产气自反应（如食人鱼液/硝酸废液禁完全死封，需用专用排气安全盖）后立即旋紧密封盖。"
        "MISSING_LABEL" -> "【一书一签补全】未核实成分前按未知高危品单独封存，经拉曼/采样或领用台账确认后立即张贴防水中文 GHS 合规标签。"
        "DOUBLE_LOCK" -> "【双人双锁收缴】立即呼叫第二名持证安全员到场清点称重，锁入专用剧毒品防盗保险柜并登记《双人收发流向台账》。"
        else -> "【台账复核】核对入出库领用流水与双锁专柜存放状态，保留记录不少于 3 年。"
    }
}
