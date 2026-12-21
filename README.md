# typst-java 1.0.0

Java 8 及以上通过 JNI 直接使用 Typst 0.15.1。支持 PDF、逐页 PNG 和 SVG、内存文件、离线包、自定义字体、结构化诊断。运行时需要 Java 8+、API JAR 和当前平台的原生 JAR。无需 Typst CLI、Rust 或额外的 Java 依赖。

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
    implementation("cn.lihongjie:typst-java:1.0.0")
    runtimeOnly("cn.lihongjie:typst-java:1.0.0:linux-x86_64")
}
```

也可以直接使用 `build/libs/typst-java-1.0.0.jar` 和 `build/libs/typst-java-1.0.0-<平台>.jar`。每次原生构建只生成当前目标平台的库。Maven Central 正式发布后，使用方可将 mavenLocal() 换为 mavenCentral()。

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
- `compilePng` 固定为 144 dpi，每页最多约 6400 万像素，单边最多 64000 像素。`compileSvg` 返回按页排列的 UTF-8 字节。每次调用单独编译。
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

## 验证

| 命令 | 用途 |
| --- | --- |
| `./gradlew test` | Java 单元测试 |
| `./gradlew rustTest` | Rust 工作区测试 |
| `./gradlew integrationTest` | 默认在 Java 21 上从成品 JAR 加载 JNI，使用 -Xcheck:jni |
| `./gradlew test integrationTest -PtestJava=8` | 在已安装的 Java 8 上运行同一套测试，可替换为 11、17、21 等版本 |
| `./gradlew check` | 以上测试、合并 JaCoCo 报告、行覆盖率 ≥ 90%、分支覆盖率 ≥ 85% |
| `./gradlew benchmark -Prelease -Piterations=1000` | 单线程预热 10 次，逐次更换订单数据，统计平均耗时、p50 和 p95 |

中文测试默认查找 `/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc`，也可通过 `TYPST_TEST_FONT` 指定含 Noto Sans CJK SC 的字体文件。默认文件缺失且未指定时跳过这一项。报告在 `build/reports/tests/` 和 `build/reports/jacoco/test/html/index.html`。JaCoCo 仅统计 Java 生产代码。

## 部署注意事项

- 默认加载器将动态库解压到临时目录并检查 SHA-256 与 ABI。若临时目录禁止执行，使用 `-Dtypst.native.path=/absolute/path/libtypst_java.so` 指向可信库，此模式跳过资源校验，仍检查 ABI。
- Typst 0.15.1 全局保存已访问路径，文件标识空间为 16 位。长期运行时使用固定的虚拟文件名，如 order.json，将单号放进数据。不要每次创建带 UUID 的新路径。
- 适用于可信模板。JNI 调用占用本地内存并同步阻塞，建议限制并发。Java 取消线程无法强制终止排版。不可信模板、强制超时或严格内存上限应使用独立的工作进程。
- 内置字体的上游许可和声明随平台 JAR 一同提供，位于 META-INF/licenses/typst-assets。额外字体由使用方提供。

更多实现细节见 [DESIGN.md](DESIGN.md)。

## GitHub Actions 发布

[CI](https://github.com/lihongjie0209/typst-java/actions/workflows/ci.yml) 在推送 main 和提交 PR 时验证四个平台。x64 运行器还会在 Java 8 下重复运行测试。

[发布工作流](https://github.com/lihongjie0209/typst-java/actions/workflows/publish.yml) 仅允许从 main 手动触发。输入与 Gradle 一致的版本号。工作流只接受同一提交上成功的 push CI，检查 API、源码、Javadoc、四个原生 JAR、POM 和 Gradle 模块元数据。

| 模式 | 行为 |
| --- | --- |
| check | 校验产物和版本，不读取签名密钥，不上传 |
| validate | 对文件进行 GPG 签名并提交至 Central Portal，等待人工发布 |
| publish | 提交至 Central Portal，通过校验后自动发布，等待 PUBLISHED |

发布由维护者在本机签名，GitHub 只接收公开的分离签名。私钥不离开本机。发布任务从 Ubuntu 公钥服务器下载公钥，对照项目指定的指纹验签，再使用 maven-central 环境中的 CENTRAL_USERNAME 和 CENTRAL_PASSWORD 上传。已经通过 validate 的部署可在 Portal 内发布。避免重复提交，正式发布的版本无法覆盖。

在干净的 main 检出目录中运行以下命令，需要 GitHub CLI、Python 3.11+ 和本机 GPG 签名密钥。

```sh
export VERSION=1.0.0
run=$(gh run list --workflow ci.yml --branch main --event push --commit "$(git rev-parse HEAD)" --status success --limit 1 --json databaseId --jq '.[0].databaseId')
gh run download "$run" --pattern 'typst-java-*' --dir artifacts
python3 .github/scripts/central.py prepare
python3 .github/scripts/central.py sign
gh workflow run publish.yml --ref main -f version="$VERSION" -f mode=validate -F signatures=@signatures.json
```

若需验证成功后直接发布，首次触发时使用 `mode=publish`。发布前请审查 CI 产物，并确认版本号未占用。

## 许可证

本项目采用 [MIT License](LICENSE)。随附的字体与第三方软件遵循各自的许可证。
