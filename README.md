<div align="center">

# ChemPair Agent · 相容哨兵

**纯端侧 · 零联网 · 危化品混放阻断与 SDS 第10部分离线编译 Agent**

[![Track](https://img.shields.io/badge/OpenBMB%20Spark%20S2-进阶挑战赛道%20·%20让任务跑起来-06b6d4?style=for-the-badge)](https://openbmb.cn/spark-program)
[![Model](https://img.shields.io/badge/OpenBMB-MiniCPM--V%204.7%201B%20%2B%20OCR%201.0-3b82f6?style=for-the-badge)](https://github.com/OpenBMB/MiniCPM-V-Apps)
[![Hardware](https://img.shields.io/badge/Target-Huawei%20P30%20Pro%20(Kirin%20980%20ARM64)-22c55e?style=for-the-badge)](#四低成本端侧硬件兼容性实测评估华为-p30-pro-vs-诺基亚-ta-1099)
[![License](https://img.shields.io/badge/License-Apache%202.0-slate?style=for-the-badge)](LICENSE)

> **演示视频（1080p60 Motion Graphics 产品介绍片）**：[docs/demo/chempair_mg_demo.mp4](docs/demo/chempair_mg_demo.mp4) ｜ **直接下载 APK & 演示片**：[GitHub Releases v1.0.0](https://github.com/HankGuo/chempair-agent/releases/tag/v1.0.0)

</div>

---

## 一、项目叙事与核心问题：为什么不是「人眼能看清的伪需求」？

端侧视觉应用最容易掉进一个陷阱：**"人眼本来就看得清东西（比如阀门开没开、闸刀拉没拉），为什么还要塞一个 1B 多模态模型去重看一遍？"**

**ChemPair Agent（相容哨兵）** 拒绝"识别即终点"的伪需求，精准卡位在三重**人类肉眼看不出 + 云端大模型用不了**的物理与合规死角上：

| 痛点维度 | 传统巡检 / 云端方案 | ChemPair Agent 纯端侧方案 |
|---|---|---|
| **人类视觉 ≠ 化学计算** | 一线仓管/保洁/实验员看得清"84消毒液""洁厕灵"或手写废液桶成分，但人脑算不出同托盘 $N$ 个容器间 $C(N,2)$ 种反应禁忌与混合自燃红线 | **神经-符号解耦**：1B 端侧 VLM 只负责结构化读取标签；离线图引擎在毫秒级交叉计算 GB 15603-2022 禁忌矩阵与 PubChem GHS 危险反应 |
| **端侧小模型 100% 不许盲猜** | 小模型直接识图容易看花小数位（例如真机实测将盐酸 `7647-01-0` 误读为 `7467-01-0`），直接放行比不查更危险 | **Fail-Closed 拒签闭环**：CPU 拉普拉斯清晰度门控 + ACS 模 10 **CAS 数学校验位**双拦截，校验不过直接调用 **P30 Pro 原生 2.5cm 超级微距**近距复拍 |
| **地下无网 + 数据保密 + 成本红线** | 地下试剂室、防爆柜屏蔽公网信号；企业配方与随附 SDS 严禁上云；工业防爆平板 / Mac mini 成本动辄数千元 | **零公网 · 单机可跑**：针对二手仅约 600 元级的**华为 P30 Pro（Kirin 980 ARM64 CPU）**深度剪枝编译，开启**飞行模式**照常完成 OCR 编译与 PDF 封条签发 |

### 商业价值与市场锚定（2026 刚性合规窗口）
- **法规强驱动**：**2026 年 5 月 1 日**正式施行的《中华人民共和国危险化学品安全法》显著提高危化品储存合规与事故追责要求。高校实验室、医药 CRO 研发中试楼、工厂危废暂存间、物业保洁间每日均存在高频混放风险（最典型案例如 84 消毒液混放盐酸瞬时释放 $\mathrm{Cl_2}$、浓硝酸与丙酮同入有机废液桶）。
- **零改造落地门槛**：无需改造库房货架、无需安装固定防爆摄像头，复用一线闲置旧安卓旗舰（如华为 P30 Pro），**4 周内即可面向高校实验室与化工园区 EHS 部门交付离线巡检终端 + 纸质 SDS 电子化闭环工具**。

---

## 二、为什么必须使用 OpenBMB MiniCPM 技术栈？

本项目全流程深度构建在 **OpenBMB 端侧多模态生态**之上，而非泛用大模型套壳：

1. **`MiniCPM-V 4.7 1B (Q4_K_M)`（主力现场多模态巡检引擎）**
   - 同级别极少能在纯 CPU ARM64 上以 **`~2.03 GB` 总进程常驻内存（ARM64 Android 14 实测加载 `1949 MB` / 推理峰值 `2027 MB` RSS）** 同时准确理解中英文印刷标签、手写危废贴纸、液位估计与未盖帽物理状态的 1B 模型。
   - 使用 OpenBMB `471` 显式 ChatML 推理路径（绕开 `<think>` 冗长推理开销），在 Android 端直出合规结构化 JSON；并在微距复拍后将近距验证容器自动回填合并至同域托盘列表，避免丢失先序相邻容器。
2. **`MiniCPM-OCR 1.0 + PP-DocLayoutV3`（无后端零网联 SDS 第10部分编译器）**
   - 工业现场新进特种化学品（如特种电镀槽液、专利助剂）往往不在标准内置库中，供应商随货附带纸质 MSDS/SDS。
   - ChemPair 借助 **`PP-DocLayoutV3` ONNX 版面分割 + `MiniCPM-OCR 1.0` 的 `<otsl>` 表格解析能力**，离线将供应商 SDS 的第 2/7/10 部分禁配物精准解析并即时写入手机本地 SQLite（`sds_documents` 表），**让仓管现场拍完说明书，下一秒即可按企业新配方执行禁忌拦阻**。
3. **`OpenBMB/MiniCPM-V-Apps` + `tc-mb/llama.cpp-omni`（面向非高通麒麟芯片深度加固）**
   - 基于上游原生 C++ JNI 框架移除强依赖高通 Hexagon DSP 的 QNN 路径（[`qnn_vit_stub.cpp`](android/app/src/main/cpp/qnn_vit_stub.cpp)），关闭 `armv8.6-a` `v86` 专属指令以消除麒麟 980 `SIGILL` 闪退风险，并实现**单活模型严格内存互斥切换**（加载 OCR 前强制 `unload()` V4.7 1B 上下文），保证 6–8 GB 旧安卓手机绝不 OOM。

---

## 三、端侧神经-符号技术架构与全链路

<div align="center">
  <img src="docs/assets/architecture.svg" alt="ChemPair Agent Architecture" width="100%" />
</div>

### 现场工作流闭环与视觉场景展示

| 1. 无公网地下/户外现场 | 2. 光学门控与 P30 原生 2.5cm 超级微距 | 3. 混合危废桶与离线 PDF 封条 |
|:---:|:---:|:---:|
| <img src="docs/assets/scene_vault.jpg" width="280" /> | <img src="docs/assets/scene_macro.jpg" width="280" /> | <img src="docs/assets/scene_waste_drum.jpg" width="280" /> |
| 飞行模式下独立运行，补光灯辅助暗室防爆柜巡检 | 拉普拉斯 `var < 42.0` 或 CAS 校验位报错时直接唤起原生微距复拍 | 监测废液桶 `>80%` 液位红线与多组分自反应，核验通过后签发 SHA-256 PDF |

<div align="center">
  <img src="docs/assets/app_main_screen.png" alt="Android App Main Screen" width="280" />
</div>

---

## 四、低成本端侧硬件兼容性实测评估（华为 P30 Pro vs 诺基亚 TA-1099）

基于本工程在真实 ARM64 Android 系统上的进程内存实测数据（`MiniCPM-V 4.7 1B` 推理峰值 **RSS = `2027 MB`**；`MiniCPM-OCR 1.0` 推理期 **RSS = `1702 MB`**）：

| 设备型号 | SoC 架构与指令集 | 内存规格 | 光学条件 | 是否推荐运行 ChemPair Agent |
|---|---|---|---|---|
| **华为 P30 Pro** *(推荐主力机)* | 麒麟 980 (`arm64-v8a`, 支持原生 `dotprod` + `fp16` 矩阵加速) | **6 GB / 8 GB RAM** | 徕卡 2.5cm 超级微距 + 5x 潜望长焦（App 已穿透系统原生调用） | **强烈推荐，完整胜任**：`2.03 GB` RSS 内存充裕，配合 `dotprod` 纯 CPU 推理迅速稳定，微距镜头直接补足 1B 小字识别闭环 |
| **诺基亚 TA-1099** *(Nokia X6 国行版)* | 高通骁龙 636 (14nm Kryo 260, ARMv8.0-A，**无 `dotprod` 指令**，无 NPU) | `3 GB` / `4 GB` / `6 GB` | 普通 16MP 定焦距（无超级微距） | **仅 `6 GB RAM` 高配版可作备用机运行，3GB/4GB 版不建议：** Android 系统自身占约 1.6–2.0 GB，3GB/4GB 机型加载 2.03 GB VLM 极易触发 `lmkd` OOM 强杀；即使 6GB 版因缺乏 `dotprod`，CPU 推理速度也明显慢于 P30 Pro，且缺失 2.5cm 微距光学硬件优势 |

---

## 五、全链路真实测试与验证结果（Zero Mock）

所有测试用例均可在克隆仓库后执行 [`scripts/run_all_tests.sh`](scripts/run_all_tests.sh) 一键复现：

1. **Python 规则库编译与 CAS / GHS 单元测试**（[`core/eval/test_rules_unit.py`](core/eval/test_rules_unit.py)）
   - `chempair_rules.db`（`151,552` bytes）：覆盖 **42** 种典型高危化学品、**352** 条去重别名、**24** 条类别禁忌、**14** 条反应组专项规则、**304** 条 PubChem GHS Rev.11 危害语句 —— **`4 tests OK`**。
2. **主机真实 `MiniCPM-V 4.7 1B` & `MiniCPM-OCR 1.0` GGUF 端到端评估**（[`core/eval/test_llama_host_eval.py`](core/eval/test_llama_host_eval.py)）
   - 基于 `/opt/homebrew/bin/llama-mtmd-cli` 加载真实下载权重跨 5 大核心业务场景推理并通过规则裁决 —— **`5/5 Scenarios PASSED`**（含 84+盐酸致命产毒气、`blur_var=2.5` 模糊零延迟拦截、丙酮/硝酸混合废液桶、SDS 第 10 部分 OCR 抽取与整改后通过核验）。
3. **Android JVM 单元测试 & 真 SQLite 集成测试**（`./gradlew testDebugUnitTest`）
   - `CasValidatorAndEvidenceTest` (4), `CompatibilityAndAgentIntegrationTest` (7，含广角+微距跨帧合并防漏检集成测试), `ImageQualityGateTest` (4), `ModelRegistryAndPromptsTest` (2) —— **`17 tests PASSED, 0 failures, 0 skipped`**。
4. **ARM64 Android 14 真模型全量插桩测试**（[`EndToEndInstrumentationTest.kt`](android/app/src/androidTest/java/com/chempair/agent/EndToEndInstrumentationTest.kt) + [`scripts/android_emulator_e2e.py`](scripts/android_emulator_e2e.py)）
   - 在 4GB ARM64 Android 模拟器内真实推送并运行完整 `MiniCPM-V 4.7 1B`（`1.65 GB`）与 `MiniCPM-OCR 1.0 + PPDocLayoutV3`（`1.50 GB`）全部 **7 项**测试（耗时 `588.5s`，`0 failed`）：
     - `test01`–`test04`: 原生库 `libchempair_native.so` 加载、SQLite 资产拷贝与迁移、光学门控、SHA-256 链及生成合法 `%PDF-` 报告；
     - `test05`（**实机广角误差捕获 + 微距跨帧回填闭环真实验证**）：广角下 1B 模型将盐酸误读为 `7467-01-0`，`CasValidator` 当场触发 `NEEDS_MACRO_RECAPTURE`（`rssMb = 2027 MB`）；随后 P30 近距微距图精确锁定 `7647-01-0`（`casCheckPassed = true`）并自动与广角 1 号瓶（`84 消毒液 7681-52-9`）合并裁决为 **`REMEDIATION_REQUIRED`**（检出 `FATAL` 剧毒氯气反应，绝不因单独重拍而误放行）；
     - `test06`（**热切换单活 OCR + PP-DocLayoutV3 编译 SDS**）：卸载 V4.7 后加载 `MiniCPM-OCR 1.0`（`rssMb = 1702 MB`），利用 ONNX Runtime (`DirectFloatBuffer` + `XNNPACK`) 自动切割 5 个版面区块并解析 `<otsl>` 表格，成功入库 `cas=7681-52-9` 及 `[强酸:INORG_ACID, 盐酸:7647-01-0, ...]`，随后干净卸载（`rssMb = 1065 MB`）；
     - `test07`（Espresso UI 交互）：实测点击自检与巡检弹窗红线闭环流程正常。

---

## 六、开源复现与华为 P30 Pro 一键部署指南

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

### 3. 一键安装到华为 P30 Pro 并免 Root 推送模型与路测样图
将华为 P30 Pro 开启 **USB 调试** 连接电脑后运行（支持跳过手动官网下载，自动同步全部 5 个模型文件与 5 张测试样图至手机 `/sdcard/Android/data/com.chempair.agent/files/models/` 与相册 `/sdcard/Pictures/ChemPairEval/`）：
```bash
./scripts/push_models_to_phone.sh
```
拔掉数据线、打开手机飞行模式，即可携带前往仓库/实验室/户外开展纯离线合规巡检！
