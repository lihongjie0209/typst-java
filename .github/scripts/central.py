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


def prepare():
    version = os.environ["VERSION"]
    require(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version), "Expected x.y.z")
    base = f"typst-java-{version}"
    require(not ROOT.exists(), "Staging directory already exists")
    dest = ROOT / "cn/lihongjie/typst-java" / version
    dest.mkdir(parents=True)
    primary = Path("artifacts/typst-java-ubuntu-24.04")
    pom = primary / "publications/sdk/pom-default.xml"
    tree = ElementTree.parse(pom)
    for name, expected in [("groupId", "cn.lihongjie"), ("artifactId", "typst-java"), ("version", version)]:
        require(tree.findtext("{*}" + name) == expected, f"Unexpected {name}")
    licenses = {
        "MIT": ("MIT License", "https://opensource.org/license/mit"),
        "Apache-2.0": ("Apache License, Version 2.0", "https://www.apache.org/licenses/LICENSE-2.0.txt"),
    }
    selected = os.environ["RELEASE_LICENSE"]
    check_only = os.environ.get("MODE") == "check"
    require(check_only or selected in licenses, "Select the approved release license")
    for field in ("developers/{*}developer/{*}name", "scm/{*}url"):
        require(tree.findtext("{*}" + field), f"Missing {field}")
    require(tree.find("{*}licenses") is None, "Unexpected existing license metadata")
    license_xml = ""
    if not check_only:
        name, url = licenses[selected]
        license_xml = (f"<licenses><license><name>{name}</name><url>{url}</url>"
                       "<distribution>repo</distribution></license></licenses>")
    # Preserve Gradle's metadata marker in the generated POM.
    content = pom.read_text().replace("</project>", license_xml + "\n</project>")
    ElementTree.fromstring(content)
    (dest / f"{base}.pom").write_text(content)
    module = primary / "publications/sdk/module.json"
    metadata = json.loads(module.read_text())
    component = metadata["component"]
    require((component["group"], component["module"], component["version"]) ==
            ("cn.lihongjie", "typst-java", version), "Unexpected Gradle module coordinates")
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
    for runner, (classifier, library) in PLATFORMS.items():
        jar = Path(f"artifacts/typst-java-{runner}/libs/{base}-{classifier}.jar")
        path = f"native/{classifier}/{library}"
        with ZipFile(jar) as archive:
            digest = hashlib.sha256(archive.read(path)).hexdigest()
            require(digest == archive.read(path + ".sha256").decode().strip(), f"Invalid {jar}")
        shutil.copyfile(jar, dest / jar.name)
    print(f"Checked {len(list(dest.iterdir()))} files for cn.lihongjie:typst-java:{version}")


def sign():
    key = os.environ.pop("SIGNING_KEY")
    password = os.environ.pop("SIGNING_PASSWORD")
    require(key and password, "Missing signing credentials")
    files = sorted(f for f in ROOT.rglob("*") if f.is_file())
    require(len(files) == 9, "Expected exactly nine unsigned artifacts")
    with tempfile.TemporaryDirectory() as home, ZipFile(BUNDLE, "x") as bundle:
        gpg = ["gpg", "--homedir", home, "--batch", "--no-tty"]
        subprocess.run(gpg + ["--import"], input=key.encode(), check=True)
        for file in files:
            subprocess.run(gpg + ["--pinentry-mode", "loopback", "--passphrase-fd", "0",
                                  "--armor", "--detach-sign", str(file)],
                           input=password.encode(), check=True)
            signature = Path(str(file) + ".asc")
            subprocess.run(gpg + ["--verify", str(signature), str(file)], check=True)
            name = file.relative_to(ROOT).as_posix()
            bundle.write(file, name)
            bundle.write(signature, name + ".asc")
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                with file.open("rb") as stream:
                    digest = hashlib.file_digest(stream, algorithm).hexdigest()
                bundle.writestr(name + "." + algorithm, digest)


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
    {"prepare": prepare, "sign": sign, "upload": upload}[sys.argv[1]]()
