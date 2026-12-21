"""Prepare, sign and upload the tested cross-platform Maven Central bundle."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from uuid import UUID
from xml.etree import ElementTree
from zipfile import ZipFile

ROOT = Path("central-staging")
BUNDLE = Path("bundle.zip")
PLATFORMS = {
    "ubuntu-24.04": ("linux-x86_64", "libtypst_java.so"),
    "ubuntu-24.04-arm": ("linux-aarch64", "libtypst_java.so"),
    "windows-2022": ("windows-x86_64", "typst_java.dll"),
    "macos-15": ("macos-aarch64", "libtypst_java.dylib"),
}


def require(condition, message):
    if not condition:
        raise SystemExit(message)


EXTENSIONS = ("typst-java-fonts-noto-sc", "typst-java-jackson", "typst-java-micrometer")


def stage_java(primary, artifact, version):
    base = f"{artifact}-{version}"
    dest = ROOT / "cn/lihongjie" / artifact / version
    dest.mkdir(parents=True)
    pom = primary / "publications/sdk/pom-default.xml"
    tree = ElementTree.parse(pom)
    for name, expected in [("groupId", "cn.lihongjie"), ("artifactId", artifact), ("version", version)]:
        require(tree.findtext("{*}" + name) == expected, f"Unexpected {name}")
    require(tree.findtext("{*}licenses/{*}license/{*}name") == "MIT License", "Missing MIT license")
    for field in ("developers/{*}developer/{*}name", "scm/{*}url"):
        require(tree.findtext("{*}" + field), f"Missing {field}")
    shutil.copyfile(pom, dest / f"{base}.pom")
    module = primary / "publications/sdk/module.json"
    metadata = json.loads(module.read_text())
    component = metadata["component"]
    require((component["group"], component["module"], component["version"]) ==
            ("cn.lihongjie", artifact, version), "Unexpected Gradle module coordinates")
    shutil.copyfile(module, dest / f"{base}.module")
    for suffix in ("", "-sources", "-javadoc"):
        name = f"{base}{suffix}.jar"
        shutil.copyfile(primary / "libs" / name, dest / name)
    for variant in metadata["variants"]:
        for file in variant.get("files", []):
            name = file["name"]
            require(name == Path(name).name, "Invalid module filename")
            require(hashlib.sha256((dest / name).read_bytes()).hexdigest() == file["sha256"],
                    f"Variant checksum mismatch for {name}")
    if artifact == "typst-java-fonts-noto-sc":
        with ZipFile(dest / f"{base}.jar") as archive:
            require(archive.read("META-INF/licenses/NotoSansCJK-OFL.txt"), "Missing OFL")
            digest = hashlib.sha256(archive.read("NotoSansCJKsc-Regular.otf")).hexdigest()
            require(digest == "2c76254f6fc379fddfce0a7e84fb5385bb135d3e399294f6eeb6680d0365b74b",
                    "Unexpected Noto font")
    return dest


def prepare():
    version = os.environ["VERSION"]
    require(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version), "Expected x.y.z")
    require(not ROOT.exists(), "Staging directory already exists")
    primary = Path("artifacts/typst-java-ubuntu-24.04")
    dest = stage_java(primary, "typst-java", version)
    for extension in EXTENSIONS:
        stage_java(primary / "extensions" / extension, extension, version)
    base = f"typst-java-{version}"
    for runner, (classifier, library) in PLATFORMS.items():
        jar = Path(f"artifacts/typst-java-{runner}/libs/{base}-{classifier}.jar")
        path = f"native/{classifier}/{library}"
        with ZipFile(jar) as archive:
            digest = hashlib.sha256(archive.read(path)).hexdigest()
            require(digest == archive.read(path + ".sha256").decode().strip(), f"Invalid {jar}")
        shutil.copyfile(jar, dest / jar.name)
    print(f"Checked {len(artifacts())} files for cn.lihongjie:typst-java:{version}")


FINGERPRINT = "D1DA65A89D72B65F80CB81114EF309596E5701D7"


def artifacts():
    files = sorted(f for f in ROOT.rglob("*") if f.is_file())
    require(len(files) == 9 + 5 * len(EXTENSIONS), "Unexpected unsigned artifact count")
    return files


def sign():
    # Run locally. Only detached public signatures are passed to the workflow.
    signatures = {}
    for file in artifacts():
        signatures[file.name] = subprocess.check_output(
            ["gpg", "--local-user", FINGERPRINT, "--armor", "--output", "-",
             "--detach-sign", str(file)], text=True)
    Path("signatures.json").write_text(json.dumps(signatures))


def bundle():
    signatures = json.loads(os.environ.pop("SIGNATURES"))
    files = artifacts()
    require(set(signatures) == {f.name for f in files}, "Signature list does not match artifacts")
    with tempfile.TemporaryDirectory() as home, ZipFile(BUNDLE, "x") as archive:
        gpg = ["gpg", "--homedir", home, "--batch", "--no-tty"]
        public_key = subprocess.check_output([
            "curl", "-fsS", "--retry", "3", "--max-time", "30",
            "https://keyserver.ubuntu.com/pks/lookup?op=get&search=0x" + FINGERPRINT])
        subprocess.run(gpg + ["--import"], input=public_key, check=True)
        for file in files:
            signature = signatures[file.name].encode()
            status = subprocess.check_output(
                gpg + ["--status-fd", "1", "--verify", "-", str(file)], input=signature)
            valid = [line.split() for line in status.decode().splitlines()
                     if line.startswith("[GNUPG:] VALIDSIG ")]
            require(len(valid) == 1 and valid[0][-1] == FINGERPRINT, f"Wrong signer for {file}")
            name = file.relative_to(ROOT).as_posix()
            archive.write(file, name)
            archive.writestr(name + ".asc", signature)
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                with file.open("rb") as stream:
                    digest = hashlib.file_digest(stream, algorithm).hexdigest()
                archive.writestr(name + "." + algorithm, digest)


def upload():
    user = os.environ.pop("CENTRAL_USERNAME")
    password = os.environ.pop("CENTRAL_PASSWORD")
    require(user and password, "Missing Central user token")
    token = base64.b64encode(f"{user}:{password}".encode()).decode()
    automatic = os.environ["PUBLISH"] == "true"
    mode = "AUTOMATIC" if automatic else "USER_MANAGED"

    def post(endpoint, *args):
        # Pass the authorization header on stdin, outside argv and build logs.
        return subprocess.check_output(
            ["curl", "--disable", "--silent", "--show-error", "--fail", "--max-time", "300",
             "--request", "POST", "--header", "@-", *args,
             "https://central.sonatype.com/api/v1/publisher/" + endpoint],
            input=f"Authorization: Bearer {token}\n".encode())

    deployment = UUID(post(f"upload?name=typst-java&publishingType={mode}",
                           "--form", f"bundle=@{BUNDLE};type=application/octet-stream").decode().strip())
    print(f"Central deployment {deployment}", flush=True)
    for _ in range(120):
        result = json.loads(post(f"status?id={deployment}", "--retry", "3"))
        state = result["deploymentState"]
        print(state, flush=True)
        if state == "PUBLISHED" or (state == "VALIDATED" and not automatic):
            return
        if state == "FAILED":
            raise SystemExit(result.get("errors", "Central validation failed"))
        time.sleep(15)
    raise SystemExit(f"Check {deployment} in Central Portal before retrying")


if __name__ == "__main__":
    {"prepare": prepare, "sign": sign, "bundle": bundle, "upload": upload}[sys.argv[1]]()
