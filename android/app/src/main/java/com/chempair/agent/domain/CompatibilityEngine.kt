package com.chempair.agent.domain

/**
 * Storage-agnostic repository interface so the deterministic compatibility graph
 * can run identically inside pure JVM integration tests (sqlite-jdbc) and on Android.
 */
interface RuleStore {
    fun findByCas(cas: String): ChemicalRecord?
    fun findByAlias(query: String): List<ChemicalRecord>
    fun findSpecificPairRule(casA: String, casB: String): PairRuleRecord?
    fun findGroupConflict(groupA: String, groupB: String): GroupConflictRecord?
    fun findSdsByCas(cas: String): List<SdsCompiledEntry>
    fun saveSds(entry: SdsCompiledEntry)
    fun listSds(): List<SdsCompiledEntry>
    fun listAllChemicals(): List<ChemicalRecord>
}

data class PairRuleRecord(
    val casA: String,
    val casB: String,
    val severity: Severity,
    val action: String,
    val reactionProduct: String,
    val explanation: String,
    val regulation: String,
)

data class GroupConflictRecord(
    val groupA: String,
    val groupB: String,
    val severity: Severity,
    val action: String,
    val hazard: String,
    val regulation: String,
)

/**
 * Deterministic Neuro-Symbolic chemical compatibility & storage compliance engine.
 * Combines:
 *  1) Exact CAS pair reaction rules
 *  2) GB 15603-2022 storage category compatibility matrix
 *  3) Dynamically compiled SDS Section 10 incompatibilities
 *  4) Intra-drum mixed waste compatibility checks
 *  5) Physical container & labeling redlines
 */
class CompatibilityEngine(private val store: RuleStore) {

    fun resolveContainer(obs: ObservedContainer): ObservedContainer {
        val casNorm = CasValidator.normalize(obs.rawCasCandidate)
        val casValid = if (obs.rawCasCandidate.isNullOrBlank()) null else CasValidator.isValid(casNorm)

        val resolved = LinkedHashMap<String, ChemicalRecord>()
        if (casNorm != null && casValid == true) {
            store.findByCas(casNorm)?.let { resolved[it.cas] = it }
        }

        val queries = when {
            !obs.isWasteDrum && resolved.isNotEmpty() -> emptyList()
            else -> buildList {
                if (obs.labelText.isNotBlank()) add(obs.labelText)
                addAll(obs.components)
            }
        }
        for (q in queries) {
            val tokens = q.split('+', '＋', '、', ',', '，', ';', '；', '\n', '/')
                .map { it.trim() }
                .filter { it.length >= 2 }
            for (tok in listOf(q.trim()) + tokens) {
                CasValidator.normalize(tok)?.takeIf { CasValidator.isValid(it) }?.let { c ->
                    store.findByCas(c)?.let { resolved[it.cas] = it }
                }
                for (match in store.findByAlias(tok)) {
                    resolved[match.cas] = match
                }
            }
        }

        return obs.copy(
            rawCasCandidate = casNorm ?: obs.rawCasCandidate,
            casCheckPassed = casValid,
            resolvedChemicals = resolved.values.toList(),
        )
    }

    fun evaluate(resolvedContainers: List<ObservedContainer>): List<ConflictFinding> {
        val findings = mutableListOf<ConflictFinding>()
        val seenFindingKeys = HashSet<String>()

        fun addUnique(finding: ConflictFinding) {
            if (seenFindingKeys.add(finding.id)) {
                findings.add(finding)
            }
        }

        // 1. Per-container physical / compliance redlines + intra-drum waste mix checks
        for (c in resolvedContainers) {
            if (c.fillPercent != null && c.fillPercent > 80) {
                addUnique(
                    ConflictFinding(
                        id = "OVERFILL_${c.index}",
                        severity = Severity.DANGER,
                        action = "REMEDIATE_DRAIN_WASTE",
                        title = "#${c.index} ${c.labelText} 废液/液位超 80% 安全红线 (${c.fillPercent}%)",
                        reactionOrHazard = "容器缺乏气相膨胀缓冲空间，热胀冷缩或微反应产气极易冲盖/爆桶",
                        regulation = "《实验室安全管理规范》废液桶装量不得超过总容量 80%",
                        involvedContainers = listOf(c.index),
                        emergencyGuide = EmergencyDisposalProtocols.forSingleContainer("OVERFILL"),
                    )
                )
            }
            if (c.capOpen) {
                addUnique(
                    ConflictFinding(
                        id = "CAP_OPEN_${c.index}",
                        severity = Severity.WARNING,
                        action = "CLOSE_CAP_IMMEDIATELY",
                        title = "#${c.index} ${c.labelText} 容器未拧紧/敞口",
                        reactionOrHazard = "易挥发有毒或易燃蒸气逸散，增加混放气相反应与燃爆风险",
                        regulation = "GB 15603-2022 储存容器密闭要求",
                        involvedContainers = listOf(c.index),
                        emergencyGuide = EmergencyDisposalProtocols.forSingleContainer("CAP_OPEN"),
                    )
                )
            }
            if (c.ghsLabelMissing) {
                addUnique(
                    ConflictFinding(
                        id = "MISSING_LABEL_${c.index}",
                        severity = Severity.DANGER,
                        action = "AFFIX_GHS_LABEL",
                        title = "#${c.index} ${c.labelText} 缺失合规中文安全标签 / GHS 象形图",
                        reactionOrHazard = "盲存试剂易误取混用，违反“一书一签”法定要求",
                        regulation = "《危险化学品安全法》及《危险化学品安全管理条例》化学品安全标签规范",
                        involvedContainers = listOf(c.index),
                        emergencyGuide = EmergencyDisposalProtocols.forSingleContainer("MISSING_LABEL"),
                    )
                )
            }
            for (chem in c.resolvedChemicals) {
                if (chem.controlFlag.contains("DOUBLE_LOCK") || chem.controlFlag.contains("HIGHLY_TOXIC")) {
                    addUnique(
                        ConflictFinding(
                            id = "CTRL_DOUBLE_LOCK_${c.index}_${chem.cas}",
                            severity = Severity.FATAL,
                            action = "MOVE_TO_DOUBLE_LOCK_VAULT",
                            title = "#${c.index} ${chem.nameZh} (${chem.cas}) 为剧毒/高危管控化学品，禁止存放于开放货架！",
                            reactionOrHazard = "必须执行“专用保险柜、双人收发、双人双锁”保管，不得与常规试剂混置",
                            regulation = "《危险化学品安全法》第四十一条剧毒与重大危险源专管规定",
                            involvedContainers = listOf(c.index),
                            emergencyGuide = EmergencyDisposalProtocols.forSingleContainer("DOUBLE_LOCK"),
                        )
                    )
                } else if (chem.controlFlag.contains("EXPLOSIVE_PRECURSOR")) {
                    addUnique(
                        ConflictFinding(
                            id = "CTRL_EXP_PRE_${c.index}_${chem.cas}",
                            severity = Severity.WARNING,
                            action = "VERIFY_PRECURSOR_LEDGER",
                            title = "#${c.index} ${chem.nameZh} (${chem.cas}) 属公安管控易制爆化学品",
                            reactionOrHazard = "须确保双锁柜专管及单瓶流向台账可追溯（保存不少于 3 年）",
                            regulation = "《危险化学品安全法》易制爆化学品流向与专柜管理规定",
                            involvedContainers = listOf(c.index),
                            emergencyGuide = EmergencyDisposalProtocols.forSingleContainer("PRECURSOR"),
                        )
                    )
                }
            }

            // Intra-drum (single waste container holding multiple hand-written chemicals)
            if (c.resolvedChemicals.size >= 2) {
                val list = c.resolvedChemicals
                for (i in list.indices) {
                    for (j in i + 1 until list.size) {
                        checkChemicalPair(list[i], list[j], c.index, c.index, sameContainer = true)?.let(::addUnique)
                    }
                }
            }
        }

        // 2. Inter-container N*(N-1)/2 graph compatibility conflicts (within same containment zone)
        for (i in resolvedContainers.indices) {
            for (j in i + 1 until resolvedContainers.size) {
                val cA = resolvedContainers[i]
                val cB = resolvedContainers[j]
                if (!sameStorageCompartment(cA.zoneName, cB.zoneName)) continue

                for (chemA in cA.resolvedChemicals) {
                    for (chemB in cB.resolvedChemicals) {
                        if (chemA.cas == chemB.cas) continue
                        checkChemicalPair(chemA, chemB, cA.index, cB.index, sameContainer = false)?.let(::addUnique)
                    }
                }
            }
        }

        return findings.sortedWith(compareByDescending<ConflictFinding> { it.severity.weight }.thenBy { it.id })
    }

    private fun sameStorageCompartment(zoneA: String, zoneB: String): Boolean {
        return zoneA.trim().equals(zoneB.trim(), ignoreCase = true)
    }

    private fun checkChemicalPair(
        a: ChemicalRecord,
        b: ChemicalRecord,
        idxA: Int,
        idxB: Int,
        sameContainer: Boolean,
    ): ConflictFinding? {
        val (first, second) = if (a.cas <= b.cas) a to b else b to a
        val pairScope = if (sameContainer) "同桶混装" else "同框/同格混放"
        val containerTag = if (sameContainer) "#$idxA 废液/混合容器内部" else "#$idxA [${a.nameZh}] × #$idxB [${b.nameZh}]"
        val involved = if (sameContainer) listOf(idxA) else listOf(idxA, idxB)

        // Priority 1: Exact chemical pair rule (strongest & most specific reaction physics)
        store.findSpecificPairRule(first.cas, second.cas)?.let { rule ->
            return ConflictFinding(
                id = "PAIR_${first.cas}_${second.cas}_${involved.joinToString("_")}",
                severity = rule.severity,
                action = rule.action,
                title = "$pairScope 冲突：$containerTag → ${rule.reactionProduct}",
                reactionOrHazard = rule.explanation,
                regulation = rule.regulation,
                involvedContainers = involved,
                emergencyGuide = EmergencyDisposalProtocols.forPair(first, second, "${rule.reactionProduct} ${rule.explanation}"),
            )
        }

        // Priority 2: Dynamic locally compiled SDS Section 10 cross-check
        findSdsConflict(first, second, involved, pairScope, containerTag)?.let { return it }

        // Priority 3: GB 15603-2022 Category Matrix across primary & extra hazard groups
        var worst: GroupConflictRecord? = null
        for (ga in first.allGroups) {
            for (gb in second.allGroups) {
                val gc = store.findGroupConflict(ga, gb)
                if (gc != null && (worst == null || gc.severity.weight > worst.severity.weight)) {
                    worst = gc
                }
            }
        }
        return worst?.let { gc ->
            ConflictFinding(
                id = "GROUP_${first.cas}_${second.cas}_${involved.joinToString("_")}",
                severity = gc.severity,
                action = gc.action,
                title = "$pairScope 类别禁忌：$containerTag (${a.primaryGroup} × ${b.primaryGroup})",
                reactionOrHazard = gc.hazard,
                regulation = gc.regulation,
                involvedContainers = involved,
                emergencyGuide = EmergencyDisposalProtocols.forPair(first, second, gc.hazard),
            )
        }
    }

    private fun findSdsConflict(
        a: ChemicalRecord,
        b: ChemicalRecord,
        involved: List<Int>,
        pairScope: String,
        containerTag: String,
    ): ConflictFinding? {
        val sdsA = store.findSdsByCas(a.cas)
        val sdsB = store.findSdsByCas(b.cas)
        fun hitsIncompats(sdsList: List<SdsCompiledEntry>, target: ChemicalRecord): String? {
            for (sds in sdsList) {
                for (item in sds.section10Incompatibles) {
                    val code = item.substringAfter(':')
                    if (code == target.cas || target.allGroups.contains(code)) {
                        return item.substringBefore(':')
                    }
                }
            }
            return null
        }

        val hitA = hitsIncompats(sdsA, b)
        val hitB = hitsIncompats(sdsB, a)
        val hitKw = hitA ?: hitB ?: return null
        return ConflictFinding(
            id = "SDS_${a.cas}_${b.cas}_${involved.joinToString("_")}",
            severity = Severity.DANGER,
            action = "PROHIBITED_BY_LOCAL_SDS",
            title = "本地 SDS 第十部分禁忌：$pairScope $containerTag (命中禁配物“$hitKw”)",
            reactionOrHazard = "现场导入的供应商安全技术说明书(SDS) 第 10 节明确禁止二者混存/接触",
            regulation = "《危险化学品安全管理条例》“一书一签”及现场已编译 SDS 合规库",
            involvedContainers = involved,
            emergencyGuide = EmergencyDisposalProtocols.forPair(a, b, hitKw),
        )
    }
}
