<div align="center">

# ChemPair Agent · 相容哨兵

**纯端侧 · 零联网 · 危化品混放阻断与 SDS 第10部分离线编译 Agent**

[![Model](https://img.shields.io/badge/OpenBMB-MiniCPM--V%204.7%201B%20%2B%20OCR%201.0-3b82f6?style=for-the-badge)](https://github.com/OpenBMB/MiniCPM-V-Apps)
[![Platform](https://img.shields.io/badge/Android%20ARM64-3--Tier%20SIMD%20(baseline%2Fv82%2Fv86)-06b6d4?style=for-the-badge)](#三端侧神经-符号技术架构与全链路)
[![Verified](https://img.shields.io/badge/Dual%20Real%20Devices-Nokia%20X6%20%2B%20Huawei%20P30%20Pro-22c55e?style=for-the-badge)](#四双真机梯度实测nokia-x6--华为-p30-pro与商用化路径)
[![License](https://img.shields.io/badge/License-Apache%202.0-slate?style=for-the-badge)](LICENSE)

> **演示视频（1080p60 Motion Graphics 产品介绍片）**：[docs/demo/chempair_mg_demo.mp4](docs/demo/chempair_mg_demo.mp4)（以微距旗舰机演示商用高频巡检形态，下限全链路真机实测则在更低配的 Nokia X6 6 GB 真机完成） ｜ **直接下载 APK & 演示片**：[GitHub Releases v1.0.0](https://github.com/HankGuo/chempair-agent/releases/tag/v1.0.0)

</div>


### English Summary

**ChemPair Agent** is a **pure on-device neuro-symbolic agent for hazardous chemical compatibility auditing
and SDS Section 10 compilation**. A 1B-class vision model (`MiniCPM-V 4.7 1B` + `MiniCPM-OCR 1.0`) reads
messy container labels into a structured inventory; a **deterministic rule engine** then adjudicates every
pairwise reaction risk against `GB 15603-2022` and issues a signed PDF seal.

- **Neuro-symbolic by design** — neural perception, deterministic graph reasoning (no hallucinated verdicts)
- **Optical gating + CAS checksum** — blurry or misread labels trigger a re-capture instead of a wrong answer
- **Fail-closed boundary** — unverified input blocks the release, it never guesses
- **Zero network** — designed for explosive-proof rooms and patent-sensitive formulas that must not leave the site
- **Real-device verified** — dual-device benchmark on Nokia X6 (SD636) and Huawei P30 Pro
- **Stack** — Kotlin · C++ JNI · SQLite · MiniCPM-V · MiniCPM-OCR

> Keywords: `chemical compatibility check` · `SDS Section 10 compiler` · `hazardous chemical storage audit` · `GB 15603-2022`
> `neuro-symbolic AI` · `on-device OCR agent` · `laboratory safety automation` · `offline chemical reaction risk` ·
> `MiniCPM-V 4.7 1B` · `MiniCPM-OCR 1.0` · `OpenBMB MiniCPM` · `on-device MiniCPM-V` ·
> `chemical OCR` · `GB 15603 isolation matrix` · `OpenBMB`

---

## 一、场景价值与商业背景：面向危化品存储安全的一线端侧合规模组

在高校化学实验室、医药 CRO 研发中试车间、制造业危废暂存间及物业保洁库，日常储运合规高频面临三类风险：**多品同域混放**（例如含次氯酸钠的 84 消毒液与含盐酸洁厕灵混放瞬时释放 $\mathrm{Cl_2}$ 剧毒气体）、**手写有机废液收集桶内部自反应与超限**（如丙酮与浓硝酸混装、液位超 80%、未旋盖），以及**新进特种化学品随附纸质 SDS（安全技术说明书）难以及时纳入本地禁配清单**。

| 业务与工程维度 | 传统人工巡检 / 云端方案瓶颈 | ChemPair Agent 纯端侧闭环方案 |
|---|---|---|
| **跨品类组合风险计算** | 一线仓管与实验员能认出单一试剂名称，但难以靠人工心算同托盘 $N$ 个容器之间 $C(N,2)$ 组反应禁忌与 GB 15603-2022 隔离矩阵 | **神经提取 + 符号图谱解耦**：端侧 1B 视觉模型将杂乱包装转为结构化容器清单；确定性图谱引擎毫秒级完成多表与反应组交叉裁决 |
| **端侧边界防护（Fail-Closed）** | 远距离小字标签、表面反光或小数位模糊时，轻量视觉模型可能误读个别数字（如实测广角将 `7647-01-0` 读成 `7467-01-0`） | **光学门控 + ACS 模 10 数学校验**：CPU 拉普拉斯清晰度门控与 CAS 校验位双拦截，校验不通过即触发系统原生相机近距复拍，并将复拍结果自动回填合并至同域托盘重算 |
| **无网防爆现场与极低硬件门槛** | 地下试剂室、防爆柜屏蔽公网信号；企业专利配方与随附 SDS 严禁上云；专用工业防爆算力终端采购成本高 | **零联网低配可跑**：基于一部 2018 年老旧中端安卓机 **Nokia X6（骁龙 636 / 6 GB RAM / Android 9，无 `dotprod`、无 `fp16`、无 NPU）** 完成端到端真机实测跑通，开启飞行模式即可完成现场巡检、SDS 编译与 SHA-256 PDF 封条签发 |

### 为什么这里必须用多模态大模型，而不是传统条码 / 规则 OCR？
化学品与危废现场并无统一电子条码标准：瓶身标签混合中英文俗名与浓度标注（如 `"强力洁厕灵 / HCl 10%"`）、危废桶往往是手写混合组分贴纸（如 `"丙酮 + 浓硝酸洗液"`），且合规风险不仅取决于文字，还涉及**容器是否敞口（`cap_open`）、液位是否超过 80% 红线、GHS 象形图是否缺失**等物理状态；同时，供应商随货纸质 SDS 第 10 部分多为跨行表格。传统规则 OCR 难以跨语义解析上述非结构化图文与表格，而 **OpenBMB `MiniCPM-V 4.7 1B`（场景理解）+ `MiniCPM-OCR 1.0`（版面表格解析）** 恰好在旧手机内存边界内补齐了这一感知缺口，并交由本地确定性图谱保障最终安全裁决 100% 可解释、可追溯。

### 商业价值与商用化方向
- **合规刚性窗口**：**2026 年 5 月 1 日**正式施行的《中华人民共和国危险化学品安全法》显著提高危化品储存分类管理、现场隐患排查与可追溯台账要求。
- **低成本切入 + 阶梯式商用化**：
  1. **Demo / 试点期（零改造利旧）**：无需改造货架或布设固定防爆摄像头，普通闲置 6 GB 安卓机（本仓库已在 2018 年款 Nokia X6 上完整跑通验证）即可 4 周内面向高校院系实验室安全办、医药 CRO 中试楼与园区 EHS 部门交付离线巡检终端。
  2. **规模商用期（硬件平滑升级）**：同一套 APK 与本地 SQLite 图谱无需改动业务逻辑，部署至带 ARMv8.2 `dotprod`/`fp16` 指令及微距镜头的主流安卓终端或本质安全型工业防爆 PDA，即可将推理耗时从验证基线压缩至秒级/十秒级交互响应，并可按行业扩展化工/半导体/电镀专属禁配规则包与企业内部 SDS 知识库同步。

---

## 二、为什么基于 OpenBMB MiniCPM 技术栈构建？

本项目围绕危化品离线巡检的低内存、纯 CPU 与高可靠性约束，深度集成 **OpenBMB 端侧多模态生态**：

1. **`MiniCPM-V 4.7 1B (Q4_K_M)`（主力现场多模态巡检引擎）**
   - 在实机 **Nokia X6（骁龙 636 / Android 9）** 上仅占 **`1982 MB` 峰值 RSS**（模型冷加载仅 `5.4s`），即可同时提取中英文印刷标签、手写危废组分、液位估计与未盖帽状态。
   - 采用 OpenBMB `471` 显式 ChatML 推理路径（关闭 `<think>` 冗长输出），直出结构化 JSON；并在触发微距复拍后将近距验证容器自动合并回前序同域托盘列表，杜绝漏检相邻容器。
2. **`MiniCPM-OCR 1.0 + PP-DocLayoutV3`（无后端离线 SDS 第10部分编译器）**
   - 工业现场新进特种化学品往往不在标准内置库中，供应商随货附带纸质 MSDS/SDS。
   - 借助 **`PP-DocLayoutV3` ONNX 版面分割（`XNNPACK` + `DirectFloatBuffer`）+ `MiniCPM-OCR 1.0` 的 `<otsl>` 表格解析能力**，离线提取第 2/7/10 部分禁配物并实时写入手机本地 SQLite（`sds_documents` 表），拍完说明书即可立刻按新配方执行禁忌拦截。
3. **`OpenBMB/MiniCPM-V-Apps` + `tc-mb/llama.cpp-omni`（三档动态 ARM64 SIMD 加速分发 + 纯 CPU 加固）**
   - 移除强依赖特定厂商私有 DSP 的 QNN 路径（[`qnn_vit_stub.cpp`](android/app/src/main/cpp/qnn_vit_stub.cpp)），构建 **`baseline`（ARMv8.0-A）+ `v82`（`armv8.2-a+dotprod+fp16` + KleidiAI `neon_dotprod`）+ `v86`（`armv8.6-a+i8mm+bf16`）** 三档动态共享库：在缺失 `dotprod` 的 2018 年骁龙 636（Nokia X6）上安全回退 `baseline` 零 `SIGILL`；在 **华为 P30 Pro（麒麟 980 / 鸿蒙 4.0）** 上自动预加载 `libggml-cpu-v82.so`，实测 `MiniCPM-V 4.7 1B` 预填充吞吐从 `39.59 tok/s` 跃升至 **`103.51 tok/s`（提速 `2.61×`）**、解码达 **`26.91 tok/s`**！
4. **面向工业 EHS 落地的「一分钟涉氟/剧毒急救处置卡」与「Excel CSV 隐患台账导出」**
   - 图谱扩充至 **56 种高频高危化学品、455 条中英文俗名别名与 22 组致命专项反应**（新增新能源锂电电解液 `LiPF6` 遇酸释放剧毒 `HF`、半导体湿法 `HF + TMAH` 透皮双杀、食人鱼洗液密闭爆沸、生物实验室 `NaN3` 叠氮化钠遇酸产高爆 `HN3` 等核心场景）；
   - 检出隐患即同步输出离线 **一分钟现场应急处置指引**（[`EmergencyDisposalProtocols.kt`](android/app/src/main/java/com/chempair/agent/domain/EmergencyDisposalProtocols.kt)，如涉氟强制提示 `2.5% 葡萄糖酸钙凝胶`、遇湿易燃强制禁水扑救），并支持一键导出 **UTF-8 BOM Excel CSV 隐患台账**（[`ComplianceCsvExporter.kt`](android/app/src/main/java/com/chempair/agent/report/ComplianceCsvExporter.kt)）与防篡改 SHA-256 PDF 封条。

---

## 三、端侧神经-符号技术架构与全链路

<div align="center">
  <img src="docs/assets/architecture.svg" alt="ChemPair Agent Architecture" width="100%" />
</div>

### 现场工作流闭环与真机实拍界面

| 1. 无公网地下/户外现场 | 2. 光学门控与近距微距复拍 | 3. 混合危废桶与离线 PDF 封条 |
|:---:|:---:|:---:|
| <img src="docs/assets/scene_vault.jpg" width="280" /> | <img src="docs/assets/scene_macro.jpg" width="280" /> | <img src="docs/assets/scene_waste_drum.jpg" width="280" /> |
| 飞行模式下独立运行，补光灯辅助暗室防爆柜巡检 | 拉普拉斯 `var < 42.0` 或 CAS 校验位报错时触发系统相机近距复拍并合并重算 | 监测废液桶 `>80%` 液位红线与多组分自反应，核验通过后签发 SHA-256 PDF |

<div align="center">
  <img src="docs/assets/app_main_screen.png" alt="Real Nokia X6 Android 9 Main Screen" width="280" />
  <br/>
  <sub>真实物理机运行截图：HMD Global Nokia X6（Android 9 · 骁龙 636 · 6 GB RAM）</sub>
</div>

---

## 四、双真机梯度实测（Nokia X6 + 华为 P30 Pro）与商用化路径

本项目同时在两代真实闲置安卓物理机上完成跨代验证——以 **2018 年入门机 Nokia X6（骁龙 636 · 6 GB）** 验证最低运行下限，以 **2019 年退役旗舰 华为 P30 Pro（`VOG-AL00` · 麒麟 980 · 8 GB · HarmonyOS 4.0）** 验证 `ARMv8.2-A v82` 硬件加速与微距光学巡检的实用生产力：

### 1. 双物理真机实测硬指标（零 Mock）

| 实测维度 | 下限压测机：Nokia X6 (`TA-1099`) | 主力巡检机：华为 P30 Pro (`VOG-AL00`) | 工程意义 |
|---|---|---|---|
| **SoC 与系统环境** | 骁龙 636 (`sdm660`), 6 GB RAM, Android 9 | **麒麟 980 (`kirin980`, 4×A76 + 4×A55), 8 GB RAM, HarmonyOS 4.0 (API 29)** | 覆盖纯 Android 与鸿蒙 APK 兼容环境及跨代异构芯片 |
| **CPU 指令与命中后端** | `dotprod=false, fp16=false` → **`baseline`** | `asimddp=true, fphp=true, i8mm=false` → **自动命中新增 `v82` 加速库** | 修复上游仅含 `baseline/v86` 导致麒麟 980 等 ARMv8.2 芯片降速的缺口 |
| **`MiniCPM-V 4.7 1B` 算力实测** | 全图端到端 `227.6s`，峰值 `1982 MB` RSS | 实测 `v82` 预填充 **`103.51 ± 0.42 tok/s`**（较 `baseline` `39.59 tok/s` **提速 `2.61×`**），文本解码 **`26.91 ± 0.83 tok/s`**（提速 `1.27×`） | 4 线程精准跑满 4 颗 Cortex-A76 大中核，预填充吞吐翻倍以上 |
| **光学与存储余量** | 普通双摄，可用闪存紧张时单驻 V4.7 | 230 GB 闪存（余 `146 GB`）轻松双模型常驻；系统原生相机直调 **2.5cm 超级微距 / 5x 长焦** 拍清毫米级腐蚀 CAS | 同一套 APK 自适应高低配光学与存储条件 |

> **存储空间提示**：两套模型合计约 `3.15 GB`（`MiniCPM-V 4.7 1B` 约 `1.65 GB` + `MiniCPM-OCR 1.0` 约 `1.50 GB`）。若旧机剩余存储紧张（如实测机 `/data` 仅余 `3.3 GB`），建议日常常驻主力 `MiniCPM-V 4.7 1B`（保留 `1.6 GB` 以上系统余量），或在释放 ≥4 GB 空间后双模型共存。

### 2. 商用化硬件平滑升级路径

| 部署阶段 | 推荐硬件档位 | 预期收益（复用 100% 同一套 APK） |
|---|---|---|
| **Demo 验证 / 极低成本试点** | **Nokia X6（6 GB / 骁龙 636）** 等旧安卓机（二手约 200 元级） | 已真机验证 100% 跑通全链路、零 OOM、温升可控，验证技术可行性与下限门槛 |
| **实验室 / 园区高频巡检** | 支持 `ARMv8.2+ dotprod/fp16` 与微距镜头的中高配安卓机（如骁龙 8 系 / 天玑旗舰平台） | 利用 `dotprod` + `fp16` 矩阵加速与高主频大核大幅压缩单帧推理耗时，原生微距进一步提升小字 CAS 一次通过率 |
| **化工企业规模商用** | 具备 Ex 防爆认证的 ARM64 工业 PDA / 三防终端（8 GB+ RAM） | 零代码重构直接部署，对接企业本地私有 SDS 知识库与 EHS 台账归档 |

---

## 五、工程踩坑复盘、能力边界与开源可复用模块

为了便于社区开发者直接复用本项目沉淀的端侧工程经验，以下整理了在真实 ARM64 安卓机上落地 **MiniCPM-V 4.7 1B + MiniCPM-OCR 1.0** 过程中的关键问题、解法与真实边界：

### 1. 关键踩坑与根因修复
1. **`MiniCPM-V 4.7 1B` 在 Android JNI 触发模板解析 `SIGABRT`**：直接调用 `common_chat_format_single` 会因模板语法抛出 `std::invalid_argument`。在 [`llama_jni.cpp`](android/app/src/main/cpp/llama_jni.cpp) 中为 `mv=471` 切换为显式 ChatML `<|im_start|>` 构造并补充异常捕获，实现稳定结构化 JSON 输出。
2. **跨芯片纯 CPU 兼容与 6 GB 内存防 OOM**：通过 [`qnn_vit_stub.cpp`](android/app/src/main/cpp/qnn_vit_stub.cpp) 剥离厂商专属 QNN 依赖，配合 `-DGGML_NATIVE=OFF` 通用 `arm64-v8a` 编译消除 `dotprod=false` 旧芯片 `SIGILL` 风险；在 [`AgentInferenceService.kt`](android/app/src/main/java/com/chempair/agent/ml/AgentInferenceService.kt) 中严格执行单活模型切换（加载 OCR 前强制 `unload()` V4.7），使峰值 RSS 稳控在 `1.98 GB`（V4.7）与 `~2.68 GB`（OCR 峰值）。
3. **1B 视觉模型小数位误读 + 微距复拍丢失上下文**：实测广角下 1B 模型会将盐酸 `7647-01-0` 误读为 `7467-01-0`，且单拍 2 号瓶微距若不合并前序托盘状态会遗漏 1 号瓶（84 消毒液）导致误放行。本项目在 [`AgentStateMachine.kt`](android/app/src/main/java/com/chempair/agent/domain/AgentStateMachine.kt) 中引入 **ACS 模 10 CAS 校验拦截 + 同区域跨帧容器回填合并**，并在 [`LocalRuleDatabase.kt`](android/app/src/main/java/com/chempair/agent/data/LocalRuleDatabase.kt) 屏蔽 `"ACID"` 等泛类别停止词，彻底消除误放行与误匹配。

### 2. 明确的能力边界（诚实披露）
- **算力与耗时边界**：在缺失 `dotprod`/`fp16` 的旧代中端芯片（实测 Nokia X6 骁龙 636）上，单帧视觉推理需 `227.6s`、5 区块 SDS 全页 OCR 需 `957.2s`，仅适合低频核验/Demo 验证；高频现场快拍需部署在支持 `ARMv8.2+ dotprod/fp16` 的设备。
- **内存与存储边界**：单活视觉模型常驻约 `~2.0 GB` RSS，**要求设备至少具备 `6 GB` RAM**（`3–4 GB` 机型极易被系统 `lmkd` 强杀）；同时存放双模型（`3.15 GB`）需手机保留至少 `4 GB` 可用存储空间。
- **规则与评测样本边界**：内置 SQLite 知识库已扩展至 **56 种高频危化品、455 条中英文俗名别名与 22 组高危反应对**，长尾专有化学品依赖现场拍摄供应商纸质 SDS 通过 `MiniCPM-OCR 1.0` 动态入库；仓库内置的 7 组自动化回归图（[`core/eval/generate_eval_images.py`](core/eval/generate_eval_images.py)，涵盖 84+洁厕灵、高斯失焦拦截、危废桶混装超限、次氯酸钠 SDS、整改复核、新能源锂电 `LiPF6+盐酸` 释 `HF`、半导体电子级 `HF` SDS 第10部分）为保障跨机 CI 100% 确定性复现而生成的标准靶标图，全程均由真实 GGUF 权重推理（零 Mock，`7/7` 场景全通过），真实仓间曲面反光或重腐蚀瓶签在实操中会更高频触发光学/CAS 门控引导近距/微距补拍。

### 3. 社区可直接复用的 4 个独立模块
- **纯 CPU 通用 ARM64 MiniCPM JNI 桥接层**（[`android/app/src/main/cpp/`](android/app/src/main/cpp/) + [`NativeLlamaBridge.kt`](android/app/src/main/java/com/chempair/agent/ml/NativeLlamaBridge.kt)）：支持 V4.7 1B 与 OCR 1.0 单活热切换、内存 RSS 监控与显式 ChatML 推理。
- **Android ONNX Runtime `PP-DocLayoutV3` 版面分割器**（[`LayoutDetector.kt`](android/app/src/main/java/com/chempair/agent/ml/LayoutDetector.kt) + [`OcrLayout.kt`](android/app/src/main/java/com/chempair/agent/ml/OcrLayout.kt) + [`OcrMarkdown.kt`](android/app/src/main/java/com/chempair/agent/ml/OcrMarkdown.kt)）：采用 `DirectFloatBuffer` 与 `XNNPACK` 加速，内置 `<otsl>` 表格转 Markdown 解析器。
- **可扩展危化品相容性知识库编译工具链**（[`core/data/build_knowledge_db.py`](core/data/build_knowledge_db.py)）：修改 JSON 即可一键校验 CAS 合法性并生成 Android 端离线 `SQLite` 资产库。
- **防篡改 SHA-256 证据链与原生离线 PDF 封条引擎**（[`EvidenceChain.kt`](android/app/src/main/java/com/chempair/agent/domain/EvidenceChain.kt) + [`CompliancePdfExporter.kt`](android/app/src/main/java/com/chempair/agent/report/CompliancePdfExporter.kt)）：零第三方付费 PDF SDK 依赖，直接复用 Android 原生 `PdfDocument`。

### 4. CSV 台账导出说明（源代码版）

- 保留原 15 列和 UTF-8 BOM；导入方需接受新的风险状态 `NEEDS_REVIEW`（待复核）。
  需要补拍、未完成、无观察项或缺少对应证据的记录，即使没有列出发现项，也不能当作 `SAFE`。
  已有告警仍保留原级别。未携带图像摘要的内置演示记录不能作为通过凭据。
- “巡检时间”取该条决策写入证据链的时间（按设备本地时区显示），不再填导出时间。
  此时间不是相机快门时间。记录无法逐条对应或链校验失败时，时间留空，校验列标记 `BROKEN`。
- `VALID` 只表示本地哈希链及有限的决策元数据一致；不表示原图、来源、整份 CSV 或现场状态经过独立认证。
  现有元数据没有明确的演示来源标识，不能据此推断记录一定来自实拍。请保留人工复核。

导出回归测试仅使用虚构记录，不依赖相机、模型或实地数据。在已配置好的 Android 项目中运行：

```bash
cd android
./gradlew :app:testDebugUnitTest --tests 'com.chempair.agent.report.ComplianceCsvExporterTest'
# 以下测试需连接项目支持的 Android 设备
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.chempair.agent.report.ComplianceCsvExportInstrumentedTest
```

---

## 六、全链路真实测试与验证结果（Zero Mock）

所有测试用例均可在克隆仓库后执行 [`scripts/run_all_tests.sh`](scripts/run_all_tests.sh) 复现：

1. **真实物理机 Nokia X6（6 GB / Android 9 / 骁龙 636）全套 7 项插桩实测**
   - 阶段 A（`test01`–`test05`，真实 `MiniCPM-V 4.7 1B`）：**`5/5 PASSED`**（`236.5s`，峰值 `1982 MB` RSS，准确拦截 84 消毒液+盐酸混放）
   - 阶段 B（`test06`，真实 `MiniCPM-OCR 1.0 + PP-DocLayoutV3`）：**`1/1 PASSED`**（`957.2s`，准确抽出 `7681-52-9` 及全部 6 项第 10 部分禁配物）
   - 亮屏 UI 闭环交互（`test07`）：**`1/1 PASSED`**（`12.2s`）
2. **ARM64 Android 14（带 `dotprod`+`fp16`）全量 7 项真模型插桩回归**（[`EndToEndInstrumentationTest.kt`](android/app/src/androidTest/java/com/chempair/agent/EndToEndInstrumentationTest.kt)）
   - 全部 **`7/7 PASSED`**（`0 failed`）：完整验证广角 1B 误读 `7467-01-0` → `CasValidator` 拦截 `NEEDS_MACRO_RECAPTURE` → 微距精准锁定 `7647-01-0` 并回填合并 1 号瓶 `84 消毒液` → 判定 `REMEDIATION_REQUIRED`，以及热切换 OCR 编译 SDS 入库与合法 `%PDF-` 报告导出。
3. **Android JVM 单元测试 & 真 SQLite 集成测试**（`./gradlew testDebugUnitTest`）
   - `CasValidatorAndEvidenceTest` (4)、`CompatibilityAndAgentIntegrationTest` (7，含广角+微距跨帧合并防漏检集成测试)、`ImageQualityGateTest` (4)、`ModelRegistryAndPromptsTest` (2) —— **`17 tests PASSED, 0 failures, 0 skipped`**。
4. **主机真实 `MiniCPM-V 4.7 1B` & `MiniCPM-OCR 1.0` GGUF 端到端评估**（[`core/eval/test_llama_host_eval.py`](core/eval/test_llama_host_eval.py)）
   - 基于 `/opt/homebrew/bin/llama-mtmd-cli` 加载真实权重跨 7 大工业与实验室场景（含锂电 `LiPF6+HCl` 释 `HF` 与半导体 `HF` SDS 第10部分编译）推理并裁决 —— **`7/7 Scenarios PASSED`**。
5. **Python 规则库编译与 CAS / GHS 单元测试**（[`core/eval/test_rules_unit.py`](core/eval/test_rules_unit.py)）
   - `chempair_rules.db`（`167,936` bytes）：覆盖 **56** 种典型高危化学品、**455** 条去重别名、**24** 条类别禁忌、**22** 条反应组专项规则、**304** 条 PubChem GHS Rev.11 危害语句 —— **`4 tests OK`**。

---

## 七、开源复现与安卓真机一键部署指南

### 1. 拉取源码与底层 C++ 依赖
```bash
git clone https://github.com/HankGuo/chempair-agent.git
cd chempair-agent
./scripts/setup_thirdparty.sh
```

### 2. 编译知识库、下载模型并构建 ARM64 APK
```bash
./scripts/download_models.sh
python3 core/data/build_knowledge_db.py
cd android && ./gradlew assembleDebug && cd ..
```

### 3. 一键安装到安卓手机（如 Nokia X6 / 任意 6 GB+ ARM64 机型）并免 Root 推送模型
将手机开启 **开发者选项 → USB 调试** 连接电脑后运行（支持跳过手机端下载，自动安装 APK 并推送模型权重至 `/sdcard/Android/data/com.chempair.agent/files/models/` 与 5 张测试样图至相册 `/sdcard/Pictures/ChemPairEval/`）：
```bash
./scripts/push_models_to_phone.sh
```
> 若电脑同时连接多台设备，可在命令前指定 `ANDROID_SERIAL=<设备序列号>`；若手机可用存储不足 `4 GB`，可仅保留 `minicpm-v-4_7-1b/` 主力视觉模型（`1.65 GB`）。

拔掉数据线、打开手机**飞行模式**，即可直接携带前往仓库、实验室或户外开展纯离线合规巡检！

---

## 八、开源协议与上游致谢（License & Attribution）

- 本仓库原创业务代码与规则图谱引擎基于 **[Apache License 2.0](LICENSE)** 开源发布。
- 本项目端侧多模态 JNI 桥接与版面解析管线基于 **[OpenBMB/MiniCPM-V-Apps](https://github.com/OpenBMB/MiniCPM-V-Apps)**（`MIT License, Copyright (c) 2026 tc-mb`）及 **[tc-mb/llama.cpp-omni](https://github.com/tc-mb/llama.cpp-omni)**（`MIT License, Copyright (c) 2023-2026 The ggml authors`）二次开发与跨芯片适配，完整第三方版权声明详见 [`NOTICE`](NOTICE)。

<details>
<summary><sub>微信公众号 · 扫码关注「算力白肉」</sub></summary>

<img src="./assets/wechat_qr.jpg" alt="公众号「算力白肉」二维码" width="120"/>

</details>
