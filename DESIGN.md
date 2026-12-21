# typst-java 1.0.0 设计

面向 Java 8+ 的嵌入式 Typst 编译库。首版优先支持可信模板生成 PDF，适合报表、合同和批量文档。调用方只需 Java 8 或更新版本的运行环境和匹配平台的依赖，无需安装 Typst CLI 或 Rust。开发本地库时需要 Rust 工具链。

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
| native/core/ | 纯 Rust 编译逻辑、字体、内存 World、诊断转换和 PDF 导出 |
| native/jni/ | Rust cdylib，负责 JNI 类型转换、句柄表和异常边界 |
| src/test/java/ | Java 单元测试、从成品 JAR 运行的跨版本集成测试及基准 |

Rust workspace 提交 Cargo.lock。首版按 Typst 0.15.1 对齐 typst、typst-pdf 和 typst-assets，JNI 使用 jni 0.22 系列。升级时先跑排版回归和兼容性测试。Java 无需预览特性。

每次编译只进入一次 JNI。内部类的签名如下。

```java
final class NativeBridge {
    static native int abiVersion();
    static native long create(byte[][] fonts);
    static native byte[][] compile(long handle, int format, byte[] entryUtf8,
        byte[][] packages, byte[][] pathsUtf8, byte[][] contents);
    static native void destroy(long handle);
}
```

NativeResult 解码 JNI 返回的二维字节数组。第 0 行是诊断，后续每行存放一份 PDF 或一页图片，失败时只返回诊断行。诊断数量、字符串字节数、行列和列表长度均为四字节大端整数，严重性占一个字节。Java 层统一映射为公开结果或异常。文件路径与内容按索引对应，Rust 再次校验长度和路径。源码用标准 UTF-8 字节传递，避免混用 JNI Modified UTF-8。PDF 直接返回 byte[]。遍历数组时及时释放局部引用，避免在排版期间固定 Java 堆内存。

### 编译流程

1. 创建引擎时解析内置字体与用户字体，构建 FontBook。用户字体优先，默认不扫描系统字体。内置字体不保证覆盖中文，调用方提供有授权的中文字体。首次解析后跨请求复用。
2. 每次调用创建独立 World，提供标准库、入口、文件、字体和日期。只从本次文件表读取资源，支持相对路径、include、import、图片和 JSON。按文件标识缓存 Source 和 Bytes，编译结束释放请求级缓存。日期使用调用开始时的 UTC 时间，按 Typst 请求的偏移换算。
3. 调用 typst::compile::<PagedDocument>，保留警告。编译成功后调用 typst_pdf::pdf，合并导出诊断。World 仍有效时解析源码位置。
4. 将结果复制回 Java。首版不暴露中间文档句柄。PNG、SVG 逐页导出，Java 层用 PageResult 接收。

## 并发、生命周期与边界

- Rust 用非零递增 ID 映射 Arc<Engine>，不向 Java 暴露指针。查询时在锁内克隆 Arc，立即解锁。destroy 移除映射，已取得 Arc 的请求继续完成，之后查找失败视为已关闭。Java 用原子交换将句柄置零，PhantomReference 与引用队列只做遗漏关闭时的兜底。
- JNI 环境指针和局部引用只在调用线程使用。Rust 工作线程只访问 Rust 数据。JNI 入口捕获可展开的 panic，保留 JVM 已挂起异常。进程中止、内存耗尽或本地崩溃无法靠该机制隔离。
- 服务端用有界执行器限制同时编译数，结合文档规模实测吞吐、峰值 RSS 和延迟。Java 超时或线程中断不保证停止原生编译。需要强制超时或执行不可信模板时，使用独立工作进程并限制 CPU、内存和时间。
- 虚拟文件名统一用相对路径和正斜杠，拒绝盘符、反斜杠、空段、点段及 NUL。模板内引用按 Typst 虚拟路径解析，根目录限定在文件表。只允许显式注册的离线包，禁止回退到宿主文件系统或网络。首版不支持在线下载 @preview 包。

## 分发与验收

构建 typst-java API JAR 和按 classifier 区分的原生 JAR，两者使用相同版本。先验证 linux-x86_64（glibc，含 WSL Linux JVM）与 windows-x86_64，再扩展 macOS ARM64。按 JVM 的 os.name 和 os.arch 选择资源，无匹配库时报告所需依赖。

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
