# typst-java 1.7.0

Java 8 及以上通过 JNI 直接使用 Typst 0.15.1。支持 PDF、逐页 PNG 和 SVG、内存文件、离线包、自定义字体、结构化诊断。运行时需要 Java 8+、API JAR 和当前平台的原生 JAR。无需 Typst CLI、Rust 或额外的 Java 依赖。

1.7.0 使用 JNI ABI 3。升级时请同时更新 Java API JAR 和平台 JAR。

## 构建与引入

使用 JDK 21 运行 Gradle 并以 --release 8 编译 SDK 和测试。开发环境需要 JDK 21、Rust stable（含 Cargo）、对应平台的系统链接器。Windows 原生构建使用 MSVC 工具链和 Visual Studio C++ Build Tools。Gradle Wrapper 已提交。Windows 命令行用 `gradlew.bat` 替代 `./gradlew`。

```sh
./gradlew build                 # 本机调试库、完整测试和覆盖率检查
./gradlew build -Prelease       # 优化构建，首次编译耗时较长
./gradlew publishToMavenLocal -Prelease
```

如果编译机内存有限，可设置环境变量 `CARGO_BUILD_JOBS=2`。Gradle 的 clean 不会清除 Cargo 缓存。

在使用方的 Gradle Kotlin DSL 中引用本地发布的版本，示例使用 Linux x86_64。

```kotlin
repositories { mavenLocal() }
dependencies {
    implementation("cn.lihongjie:typst-java:1.7.0")
    runtimeOnly("cn.lihongjie:typst-java:1.7.0:linux-x86_64")
}
```

也可以直接使用 `build/libs/typst-java-1.7.0.jar` 和 `build/libs/typst-java-1.7.0-<平台>.jar`。每次原生构建只生成当前目标平台的库。Maven Central 正式发布后，使用方可将 mavenLocal() 换为 mavenCentral()。

| JVM 平台 | classifier |
| --- | --- |
| Linux glibc / WSL x64 | linux-x86_64 |
| Linux glibc ARM64 | linux-aarch64 |
| Windows x64 | windows-x86_64 |
| macOS Apple Silicon | macos-aarch64 |

以运行 Java 的系统为准。跨平台 CI 位于 `.github/workflows/ci.yml`。在安装了 x86_64-pc-windows-gnu Rust target 和 MinGW-w64 的 Linux 上，也可以运行 `./gradlew jar nativeJar -Pmingw` 交叉打包 Windows x64 库，生产构建追加 `-Prelease`。交叉打包后需在 Windows JVM 上运行测试。

## 快速开始

```java
import io.typstjava.*;
import java.nio.file.*;

public class Hello {
    public static void main(String[] args) throws Exception {
        byte[] pdf = Typst.compilePdf("= Hello Typst");
        Files.write(Paths.get("hello.pdf"), pdf);
    }
}
```

## 1.5 模板、数据和诊断

独立文件可用 `Typst.render("classpath:templates/invoice.typ").data("order", order).pdf()`。也可传本机文件名或 InputStream。调用方提供的流由调用方关闭。多文件项目使用引擎的资源加载器。

```java
try (TypstEngine engine = TypstEngine.builder()
        .loader(b -> b.source("invoice.typ", "= Invoice\n#sys.inputs.data.name"))
        .build()) {
    TypstTemplate invoice = engine.load("invoice.typ")
            .require("data", java.util.Map.class);
    try (TypstDocument doc = invoice.render(
            java.util.Collections.singletonMap("name", "Alice")).compile()) {
        System.out.println(doc.dependencies());
    }
    try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(
            java.nio.file.Paths.get("bob.pdf"))) {
        invoice.render(java.util.Collections.singletonMap("name", "Bob")).writePdf(out);
    }
}
```

- `load` 预解析入口，语法错误抛 TypstCompileException。`check()` 可重新检查入口并获取警告。引用文件和数据相关表达式在排版时验证。`Diagnostic.format(source)` 附上出错行和指示符。
- `invoice.render(value)` 绑定到 `sys.inputs.data`。其他键使用 `invoice.render().data("order", order)`。可以多次声明 `require(key, type)`，缺失、null、类型不符都会在提交前失败。Java 16+ 支持公开 record，Java 8 可继续用 JavaBean。
- 文件改变后，由应用或文件监听器调用 `invoice.reload()`。加载器重新读入数据，入口语法检查通过后替换该模板的快照。已有请求和其他模板保持原快照。不会自动监听文件系统。
- `doc.dependencies()` 返回本次排版实际读取的文件，包括入口、子模板、包和数据。条件分支可能产生不同的依赖。
- `ResourceLoader.url("invoice.typ", url)` 从显式配置的 HTTPS 或 file 地址加载，禁止重定向。`ResourceLoader.jdbc(dataSource, "select path, content from templates where id = ?", id)` 读取路径列和二进制内容列。两种加载器均限制每个文件最多 32 MiB。
- `request.stream(path, input)`、`request.writePdf(output)` 提供流接口，内部仍会完整缓冲输入和输出。

## 1.6 中文字体与可选模块

以下模块按需加入，版本与 SDK 保持一致。核心 API 和当前平台的原生依赖仍按前文配置。

```kotlin
dependencies {
    implementation("cn.lihongjie:typst-java-fonts-noto-sc:1.7.0")
    implementation("cn.lihongjie:typst-java-jackson:1.7.0")
    implementation("cn.lihongjie:typst-java-micrometer:1.7.0")
}
```

```java
try (TypstEngine engine = TypstEngine.builder()
        .discoverFonts()
        .defaultFont("Noto Sans CJK SC", "Libertinus Serif")
        .build()) {
    int[] missing = engine.missingGlyphs("中文账单", "Noto Sans CJK SC");
    boolean available = engine.coverage("Noto Sans CJK SC").get('中');
    byte[] pdf = engine.compilePdf(CompileRequest.of("= 中文账单")).bytes();
}
```

`discoverFonts()` 使用 ServiceLoader 查找 FontProvider。中文模块包含未修改的 Noto Sans CJK SC Regular，附有 OFL 1.1 和版权声明，并将“思源黑体”作为该字体的便捷别名。可通过 `fontAlias` 增加业务别名。默认字体按参数顺序尝试，模板里的 set text 可覆盖默认值。覆盖率查询统计字体家族各字形映射的并集，不保证组合字符、复杂文字塑形或具体字重的最终显示效果。

Jackson 模块提供 `JacksonInputs.convert(mapper, order)`，复用应用的序列化规则，转换后交给 `data`。如需保留金额精度，请在 ObjectMapper 中启用 USE_BIG_DECIMAL_FOR_FLOATS 或直接传 BigDecimal。

Micrometer 模块通过 `new TypstMetrics(engine, "orders").bindTo(registry)` 注册编译、导出、错误、缓存命中、缓存未命中、源码字节数和平均耗时。为不同引擎分配不同名称，关闭引擎前先移除对应指标。

## 1.7 并发渲染

```java
try (TypstEngine engine = TypstEngine.builder()
        .loader(b -> b.source("invoice.typ", "Order #sys.inputs.data"))
        .build();
     TypstRenderer renderer = TypstRenderer.builder().engine(engine)
        .parallelism(4).queueCapacity(32).build()) {
    byte[] first = renderer.renderAsync("invoice.typ", 100).join();
    renderer.renderBatch("invoice.typ", java.util.Arrays.asList(101, 102, 103),
            pdf -> System.out.println(pdf.length));
}
```

- 异步调用在提交线程完成数据快照。未传引擎时，字符串入口按独立文件或 classpath 地址处理。也可直接提交完整 CompileRequest。队列已满或渲染器已关闭时同步抛 RejectedExecutionException，编译错误通过 future 返回。
- 批量 API 按输入顺序交付，可传 Consumer 逐份处理。返回 List 的重载在内存中保留全部结果。并发生产者共享队列，需自行处理拒绝。可查 `queueSize()`、`activeCount()` 和 `rejectedCount()`。
- close 等待已接收任务完成，工作线程内调用时只发起关闭。外部传入的引擎由调用方关闭。取消 future 无法打断已进入 JNI 的编译。
- `engine.statistics().getFontBytes()` 和 `getProjectBytes()` 统计原生字体文件和初始项目资源字节。共享字体可能计入多个引擎。统计未含语法树开销、活动文档、临时分配等，进程 RSS 需另外监控。

## 复用模板和排版结果

下面的 Java 8 示例把订单数据绑定到 `sys.inputs`。同一份排版结果可以查询、选页和多次导出。批量处理时把引擎放在循环外，每份订单单独创建请求并关闭文档。

```java
import io.typstjava.*;
import java.nio.file.*;
import java.util.Collections;

public class Invoice {
    public static void main(String[] args) throws Exception {
        try (TypstEngine engine = TypstEngine.builder()
                .loader(b -> b.source("main.typ",
                        "= Invoice <title>\nCustomer: #sys.inputs.order.customer"))
                .sourceCacheBytes(4 * 1024 * 1024)
                .build();
             TypstDocument doc = engine.render("main.typ")
                .data("order", Collections.singletonMap("customer", "Alice"))
                .compile()) {
            Files.write(Paths.get("invoice.pdf"), doc.toPdf());
            Files.write(Paths.get("cover.png"), doc.page(0).toPng(150));
            String svg = doc.page(0).toSvg();
            System.out.println(doc.headings().get(0).text());
            System.out.println(doc.query("<title>"));
            System.out.println(engine.statistics().getCacheHits());
        }
    }
}
```

- 仅需 PDF 时可调用 `engine.render("main.typ").data("order", order).pdf()`。也可以给 `CompileRequest.builder()` 添加 `data(key, value)`。字符串按数据传入，模板中不要对外部数据执行 eval。
- 支持 null、布尔、整数、有限浮点数、字符、字符串、枚举、BigInteger、BigDecimal、LocalDate、LocalDateTime、数组、Collection、字符串键 Map 和有公开 getter 的 JavaBean。大整数和高精度小数受 Typst decimal 范围限制，时间精确到秒。JavaBean 内省需要 java.desktop。循环引用或嵌套超过 64 层会失败。
- `doc.pageCount()` 返回总页数，`doc.page(0)` 是第一页，宽高单位为 pt。标题页码从 1 开始。查询支持 `heading`、`figure`、`metadata` 和 `<标签>`，返回 JSON 数组。查询接口不执行 Typst 表达式。
- `doc.toPng(PngOptions.builder().dpi(200).build())` 和 `doc.toSvg()` 返回全部页面。PDF 选页用 `doc.toPdf(PdfOptions.builder().pages(1, 1).build())`，页码从 1 开始且包含两端。选页自动关闭标签，显式启用标签与选页冲突。
- PDF 支持 `standard(PdfStandard.PDF_A_2B)` 等标准、`identifier`、`creator`、`creationTime(Instant)`、`tagged` 和 `pretty`。具体标准对内容和标签有要求，合规场景需独立验证输出。
- `engine.statistics()` 返回累计编译和导出次数、各自失败数、平均编译耗时、源码缓存命中、未命中、淘汰、条目数和源码字节数。平均编译耗时不含导出。默认每个引擎最多缓存 256 份语法树和 4 MiB 对应的 UTF-8 源码，实际内存会更高。设置 `sourceCacheBytes(0)` 可停用该缓存。`clearCaches()` 还会清理进程内共享的 Typst 记忆化缓存，统计值保留。

## 模板与字体来源

用 `templateRoot(Paths.get("templates"))`、`classpathRoot("templates")` 或自定义 `loader` 组合资源。构建引擎时读取快照，重复虚拟路径会报错。目录会递归读入内存，请只选择模板所需的目录。classpath 支持普通目录和包含目录条目的 JAR，使用上下文类加载器找到的首个目录。

通过 `engine.render(entry)` 使用快照。直接传入 `CompileRequest` 时只使用请求自带的文件和包。每次请求独立，构建器不跨线程共享。

字体可通过 `addFont`、`fontDirectory`、`classpathFonts` 或 `systemFonts()` 加载。系统字体扫描需显式开启，字体多时建议指定目录。使用 `fontAlias("Body", "Libertinus Serif")` 定义别名，`engine.fonts().list()` 和 `contains(name)` 可检查已加载字体。

## 中文报表与数据绑定

引擎可被多个线程复用。服务端可以在启动时创建，在停止接收任务后关闭。字体只在构建引擎时解析一次。示例使用自备的 Noto Sans CJK SC 字体，内置字体不保证覆盖中文。

```java
import io.typstjava.*;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class Report {
    public static void main(String[] args) throws Exception {
        try (TypstEngine engine = TypstEngine.builder()
                .addFont(Files.readAllBytes(Paths.get(args[0]))).build()) {
            CompileRequest request = CompileRequest.builder()
                    .source("main.typ", (
                        "#set text(font: \"Noto Sans CJK SC\", lang: \"zh\")\n" +
                        "#include \"header.typ\"\n" +
                        "#let data = json(\"order.json\")\n" +
                        "客户：#data.customer\n"))
                    .source("header.typ", "= 订单")
                    .file("order.json", (
                        "{\"customer\":\"张三\"}\n").getBytes(UTF_8))
                    .build();

            PdfResult pdf = engine.compilePdf(request);
            pdf.warnings().forEach(System.err::println);
            Files.write(Paths.get("order.pdf"), pdf.bytes());
            Files.write(Paths.get("first.png"), engine.compilePng(request).pages().get(0));
            Files.write(Paths.get("first.svg"), engine.compileSvg(request).pages().get(0));
        } catch (TypstCompileException e) {
            for (Diagnostic d : e.diagnostics()) {
                System.err.println(d);
                d.hints().forEach(System.err::println);
                d.trace().forEach(System.err::println);
            }
            throw e;
        }
    }
}
```

- 默认入口为 `main.typ`，用 `entry("src/start.typ")` 修改。注册路径只能是规范的相对路径，使用正斜杠。模板内部的相对引用由 Typst 解析。
- `file` 可放 JSON、CSV、图片、字体以外的其他二进制资源。用 `addFont` 注册排版字体。业务数据通过 JSON 传递，避免拼接进模板或交给 `eval`。
- `compilePng` 默认 144 dpi，每页最多约 6400 万像素，单边最多 64000 像素。`compileSvg` 返回按页排列的 UTF-8 字节。每次调用单独编译。
- 构建器复制输入字节。结果的字节数组归调用方所有，列表不可修改。警告由引擎接口保留，快捷方法只返回 PDF。
- 诊断的行和列从 1 开始，列按 UTF-16 计数，结束位置不包含在内。无位置时文件名为空或行列为 0。参数错误抛出 IllegalArgumentException，关闭后调用抛出 IllegalStateException。

## 离线包

通过包标识注册完整包内容。以下片段在已有的 engine 上运行，使用前例的静态 UTF_8 导入。

```java
String spec = "@local/report:1.0.0";
CompileRequest request = CompileRequest.builder()
        .source("main.typ", "#import \"@local/report:1.0.0\": title\n#title")
        .packageFile(spec, "typst.toml", (
                        "[package]\n" +
                        "name = \"report\"\n" +
                        "version = \"1.0.0\"\n" +
                        "entrypoint = \"lib.typ\"\n").getBytes(UTF_8))
        .packageFile(spec, "lib.typ", "#let title = [Report]".getBytes(UTF_8))
        .build();
byte[] bytes = engine.compilePdf(request).bytes();
```

依赖包也需要显式注册。项目文件与各包的根目录相互独立。缺失资源产生编译诊断，不会回退到宿主文件系统或网络。

## 固定版本的包仓库

本地目录可用 `packageDirectory("@local/report:1.2.3", path)`。仓库支持 HTTPS 和 file，按 `local/report-1.2.3.tar.gz` 解析下例的包。由应用提供可信的 SHA-256 十六进制摘要，传递依赖也需逐个声明。

```java
Path cache = Paths.get("package-cache");
PackageRepository repo = PackageRepository.at(
        java.net.URI.create("https://packages.example.org/"), cache);
try (TypstEngine engine = TypstEngine.builder()
        .loader(repo.require("@local/report:1.2.3", sha256))
        .templateRoot(Paths.get("templates")).build()) {
    Files.write(Paths.get("report.pdf"), engine.render("main.typ").pdf());
}
```

首次构建引擎时获取缺失包，缓存命中仍校验摘要。改用 `PackageRepository.offline(cache)` 可禁止下载。包大小上限为压缩后 32 MiB、解压流 64 MiB、4096 个普通文件。归档内容仅解包到虚拟文件表。

## 验证

使用 `./gradlew jmh -Prelease` 运行单线程 JMH 采样基准。使用 `./gradlew soak -Prelease -Piterations=10000` 连续生成不同订单。长测可传 `-Piterations=1000000 -Pseconds=86400`，达到数量和时间两个条件才结束。请同时监控 JVM 堆和进程 RSS。

| 命令 | 用途 |
| --- | --- |
| `./gradlew test` | Java 单元测试 |
| `./gradlew rustTest` | Rust 工作区测试 |
| `./gradlew integrationTest` | 默认在 Java 21 上从成品 JAR 加载 JNI，使用 -Xcheck:jni |
| `./gradlew test integrationTest -PtestJava=8` | 在已安装的 Java 8 上运行同一套测试，可替换为 11、17、21 等版本 |
| `./gradlew check` | 以上测试、合并 JaCoCo 报告、行覆盖率 ≥ 90%、分支覆盖率 ≥ 85% |
| `./gradlew benchmark -Prelease -Piterations=1000` | 分别测试 PDF 和一次排版导出 PDF 与 SVG，每组单线程预热 10 次，逐次更换订单数据，统计平均耗时、p50 和 p95 |

中文测试默认查找 `/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc`，也可通过 `TYPST_TEST_FONT` 指定含 Noto Sans CJK SC 的字体文件。默认文件缺失且未指定时跳过这一项。报告在 `build/reports/tests/` 和 `build/reports/jacoco/test/html/index.html`。JaCoCo 统计核心和三个可选模块的 Java 生产代码。

## 部署注意事项

- 默认加载器将动态库解压到临时目录并检查 SHA-256 与 ABI。若临时目录禁止执行，使用 `-Dtypst.native.path=/absolute/path/libtypst_java.so` 指向可信库，此模式跳过资源校验，仍检查 ABI。
- Typst 0.15.1 全局保存已访问路径，文件标识空间为 16 位。长期运行时使用固定的虚拟文件名，如 order.json，将单号放进数据。不要每次创建带 UUID 的新路径。
- 适用于可信模板。JNI 调用占用本地内存并同步阻塞，建议限制并发。Java 取消线程无法强制终止排版。不可信模板、强制超时或严格内存上限应使用独立的工作进程。
- 内置字体的上游许可和声明随平台 JAR 一同提供，位于 META-INF/licenses/typst-assets。额外字体由使用方提供。

更多实现细节见 [DESIGN.md](DESIGN.md)。

## GitHub Actions 发布

[CI](https://github.com/lihongjie0209/typst-java/actions/workflows/ci.yml) 在推送 main 和提交 PR 时验证四个平台。x64 运行器还会在 Java 8 下重复运行测试。

[发布工作流](https://github.com/lihongjie0209/typst-java/actions/workflows/publish.yml) 仅允许从 main 手动触发。输入与 Gradle 一致的版本号。工作流只接受同一提交上成功的 push CI，检查 API、源码、Javadoc、四个原生 JAR、三个可选模块、POM 和 Gradle 模块元数据。

| 模式 | 行为 |
| --- | --- |
| check | 校验产物和版本，不读取签名密钥，不上传 |
| validate | 对文件进行 GPG 签名并提交至 Central Portal，等待人工发布 |
| publish | 提交至 Central Portal，通过校验后自动发布，等待 PUBLISHED |

发布由维护者在本机签名，GitHub 只接收公开的分离签名。私钥不离开本机。发布任务从 Ubuntu 公钥服务器下载公钥，对照项目指定的指纹验签，再使用 maven-central 环境中的 CENTRAL_USERNAME 和 CENTRAL_PASSWORD 上传。已经通过 validate 的部署可在 Portal 内发布。避免重复提交，正式发布的版本无法覆盖。

在干净的 main 检出目录中运行以下命令，需要 GitHub CLI、Python 3.11+ 和本机 GPG 签名密钥。

```sh
export VERSION=1.7.0
run=$(gh run list --workflow ci.yml --branch main --event push --commit "$(git rev-parse HEAD)" --status success --limit 1 --json databaseId --jq '.[0].databaseId')
gh run download "$run" --pattern 'typst-java-*' --dir artifacts
python3 .github/scripts/central.py prepare
python3 .github/scripts/central.py sign
gh workflow run publish.yml --ref main -f version="$VERSION" -f mode=validate -F signatures=@signatures.json
```

若需验证成功后直接发布，首次触发时使用 `mode=publish`。发布前请审查 CI 产物，并确认版本号未占用。

## 许可证

本项目采用 [MIT License](LICENSE)。随附的字体与第三方软件遵循各自的许可证。
