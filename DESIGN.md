# typst-java 1.7.0 设计

面向 Java 8+ 的嵌入式 Typst 编译库。支持可信模板生成 PDF，适合报表、合同和批量文档。调用方只需 Java 8 或更新版本的运行环境和匹配平台的依赖，无需安装 Typst CLI 或 Rust。开发本地库时需要 Rust 工具链。

## Java 使用方式

最小调用返回 PDF 字节，编译失败抛出 TypstCompileException。

```java
byte[] pdf = Typst.compilePdf("= Hello Typst");
Files.write(Paths.get("hello.pdf"), pdf);
```

批量生成时复用引擎，把业务数据作为文件传入。模板只解析 JSON，客户名称中的 Typst 语法不会作为代码执行。

```java
try (TypstEngine engine = TypstEngine.builder()
        .addFont(Files.readAllBytes(Paths.get("NotoSansCJKsc-Regular.otf")))
        .build()) {
    CompileRequest request = CompileRequest.builder()
        .source("main.typ", (
                        "#set text(font: \"Noto Sans CJK SC\", lang: \"zh\")\n" +
                        "#let order = json(\"order.json\")\n" +
                        "= 订单\n" +
                        "客户：#order.customer\n"))
        .file("order.json", (
                        "{\"customer\":\"张三\"}\n").getBytes(StandardCharsets.UTF_8))
        .build();

    try {
        PdfResult result = engine.compilePdf(request);
        Files.write(Paths.get("order.pdf"), result.bytes());
        result.warnings().forEach(System.err::println);
    } catch (TypstCompileException e) {
        e.diagnostics().forEach(System.err::println);
        throw e;
    }
}
```

- Typst.compilePdf(String) 使用惰性初始化的默认引擎，入口固定为 main.typ。只需字节时使用，查看警告请用引擎接口。
- TypstEngine 实现 AutoCloseable，构建后配置不可变，可跨线程复用。close 可重复调用，关闭后新请求抛出 IllegalStateException。
- CompileRequest 默认入口为 main.typ，可通过 entry(String) 指定。source 将字符串编码为 UTF-8，file 接收任意二进制。两者共用虚拟文件表。构建时复制可变输入，拒绝重复路径、缺失入口及非法路径。
- PdfResult 包含 byte[] bytes 和不可变的 List<Diagnostic> warnings。输出数组归调用方所有。
- Diagnostic 包含严重程度、消息、可选文件名和范围、提示及调用轨迹。行列从 1 开始，结束位置不包含在内。列按 UTF-16 代码单元计数，Rust 端根据源码将字节偏移转换为列号。无源码位置时省略范围。
- 参数错误抛 IllegalArgumentException。编译和 PDF 导出错误抛 TypstCompileException，携带全部错误及警告。JNI 内部异常抛 TypstNativeException。库加载失败保留 UnsatisfiedLinkError 和平台信息。

## 模块与调用路径

| 目录 | 职责 |
| --- | --- |
| src/main/java/ | Gradle Kotlin DSL 构建，用 JDK 21 设置 --release 8，公开 API、参数校验、加载器和内部 NativeBridge |
| native/core/ | 纯 Rust 编译逻辑、字体、内存 World、诊断转换、查询和多格式导出 |
| native/jni/ | Rust cdylib，负责 JNI 类型转换、句柄表和异常边界 |
| src/test/java/ | Java 单元测试、从成品 JAR 运行的跨版本集成测试及基准 |

Rust workspace 提交 Cargo.lock。按 Typst 0.15.1 对齐 typst、typst-pdf 和 typst-assets，JNI 使用 jni 0.22 系列。升级时先跑排版回归和兼容性测试。Java 无需预览特性。

### JNI ABI 3

- create 注册字体、别名、默认字体序列、项目资源和缓存容量，返回引擎 ID。fonts 列出可用字体，cache 读取或清除缓存。
- layout 接收入口、包名、虚拟路径、文件内容和类型化输入。输入采用大端字节序与标准 UTF-8，类型标签由 InputEncoder 和 inputs.rs 共同定义。字典和数组递归解码，限制深度为 64。Java 端拒绝对象环，原生端检查截断和尾部数据。
- layout 成功返回诊断和文档描述。描述包含 64 位 ID 和每页宽高两个双精度数。export 返回诊断和 PDF 字节或逐页图像。诊断字符串带四字节长度前缀，位置为四字节整数。发生编译错误时只返回诊断。
- query 从已排版的文档读取标题或选择器结果。destroy 释放引擎或文档。unpack 将已校验的归档解压为内存中的路径和内容对。

### 模板和批量渲染

Java 保存加载器和项目快照。原生引擎持有初始文件的 Bytes，render 只传请求增量，直接编译 CompileRequest 时禁用项目叠加。显式 reload 在 Java 侧替换单个模板的快照，重载后的请求随 JNI 调用传递新文件表。文档根据 World 资源访问记录列出实际依赖。

命中相同文件标识但文本变化时，复制上一份 Source 并调用 replace 增量解析。已有文档的语法树保持不变。每次绑定输入时，复制基础库并同步更新 sys 和 std.sys。内置字体用进程级惰性初始化，额外字体按原始字节比较，通过弱引用共享解析结果。

TypstRenderer 使用固定线程数、ArrayBlockingQueue 和立即拒绝策略。按序批处理最多保留队列容量份待交付任务。外部引擎不随线程池关闭。JMH、持续运行测试和 JaCoCo 分别检验响应时间、重复排版和 Java 测试覆盖率。

### 编译与导出

1. 构建引擎时加载字体并构造 FontBook，默认不扫描系统字体。引擎按注册顺序执行资源加载器，保留虚拟文件快照。render 复制文件表，复用不可变字节。直接编译 CompileRequest 时使用请求独立的文件表。
2. 每次排版创建 MemoryWorld。文件和 sys.inputs 属于当前请求。每个引擎用文件标识和完整源码匹配语法树，按最近使用顺序淘汰。源码在锁外解析，入缓存前再次检查重复项和清理代数，避免并发填充多个相同条目或清理后回填旧条目。
3. typst::compile 生成 PagedDocument。文档持有 World，导出和查询无需重新排版，引擎关闭后已有文档仍能工作。引擎上的快捷导出方法自动关闭临时文档。调用方自行编译时用 try-with-resources 管理文档。
4. Java 统计编译时长、编译和导出成功或失败的调用总数以及失败数。Rust 统计源码缓存状态。统计快照在并发下可有短暂偏差。源码字节预算不包含解析树开销、字体、文档和进程共享的 Typst 缓存。

## 并发、生命周期与边界

- Rust 用非零递增 ID 映射 Arc<Engine> 和 Arc<Document>，不向 Java 暴露指针。查询时在锁内克隆 Arc，立即解锁。destroy 移除映射，已取得 Arc 的请求继续完成，之后查找失败视为已关闭。Java 用原子交换将句柄置零，PhantomReference 与引用队列只做遗漏关闭时的兜底。
- JNI 环境指针和局部引用只在调用线程使用。Rust 工作线程只访问 Rust 数据。JNI 入口捕获可展开的 panic，保留 JVM 已挂起异常。进程中止、内存耗尽或本地崩溃无法靠该机制隔离。
- 服务端用有界执行器限制同时编译数，结合文档规模实测吞吐、峰值 RSS 和延迟。Java 超时或线程中断不保证停止原生编译。需要强制超时或执行不可信模板时，使用独立工作进程并限制 CPU、内存和时间。
- 虚拟文件名统一用相对路径和正斜杠，拒绝盘符、反斜杠、空段、点段及 NUL。模板内引用按 Typst 虚拟路径解析，根目录限定在文件表。仓库加载器仅在构建引擎时按固定版本和摘要读取本地缓存或访问显式仓库。模板执行期间无法触发额外下载。

## 分发与验收

构建 typst-java API JAR 和按 classifier 区分的原生 JAR，两者使用相同版本。CI 覆盖 Linux glibc x64 和 ARM64、Windows x64 及 macOS ARM64。按 JVM 的 os.name 和 os.arch 选择资源，无匹配库时报告所需依赖。

加载器优先使用显式配置的绝对路径，否则从 JAR 提取动态库至进程私有目录，校验构建时记录的 SHA-256 后调用 System.load。首次调用检查 ABI 版本，版本不匹配立即失败。CI 分平台构建，在集成测试中从成品 JAR 加载并用 -Xcheck:jni 检查 JNI 调用。

| 阶段 | 验收用例 |
| --- | --- |
| 1. 最小链路 | Java 8 和 21 加载动态库，英文字符串生成可解析的单页 PDF，语法错误返回准确位置 |
| 2. 业务模板 | 中文字体、JSON、图片、子目录引用、同名文件跨请求隔离、缺失资源、中文及 emoji 后的错误列号 |
| 3. 服务与发布 | 并发编译与关闭竞态、反复创建释放、长时间内存观察、越界路径与包访问、两平台 JAR 加载和 ABI 不匹配 |

PDF 验证优先检查页数、提取文本和关键页面渲染效果，避免时间戳等元数据导致二进制比较误报。

## 接口依据

- [Typst World](https://docs.rs/typst/0.15.1/typst/trait.World.html)
- [Typst compile](https://docs.rs/typst/0.15.1/typst/fn.compile.html)
- [Typst PDF 导出](https://docs.rs/typst-pdf/0.15.1/typst_pdf/fn.pdf.html)
- [Java 21 JNI 设计规范](https://docs.oracle.com/en/java/javase/21/docs/specs/jni/design.html)
- [Rust jni](https://docs.rs/jni/0.22.5/jni/)
