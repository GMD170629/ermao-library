"""Package the pinned ML Kit native payloads as Android feature splits before signing."""

import argparse
from pathlib import Path
from subprocess import run
from zipfile import ZIP_STORED, ZipFile

ENGINES = {
    "ocr": "libmlkit_google_ocr_pipeline.so",
    "translate": "libtranslate_jni.so",
}


def destination(name: str) -> str:
    if name.startswith("assets/mlkit-google-ocr-models/"):
        return "ocr"
    for feature, library in ENGINES.items():
        if name.startswith("lib/") and name.endswith("/" + library):
            return feature
    return "base"


def split_apk(
    apk: Path,
    output: Path,
    tools: Path,
    platform: Path,
    version: str,
    code: int,
    min_sdk: int,
    target_sdk: int,
) -> None:
    # Keep the SDK bindings and ML Kit's manifest registrars in base. Neither
    # engine is called before PackageManager reports its split installed.
    with ZipFile(apk) as original:
        files = original.infolist()
        abis = {
            entry.filename.split("/")[1]
            for entry in files
            if entry.filename.startswith("lib/") and entry.filename.endswith(".so")
        }
        if not abis or not any(
            f.filename.startswith("assets/mlkit-google-ocr-models/") for f in files
        ):
            raise ValueError("Missing ABI or OCR models in release APK")
        for feature, library in ENGINES.items():
            for abi in abis:
                if original.getinfo(f"lib/{abi}/{library}").compress_type != ZIP_STORED:
                    raise ValueError("Split JNI payload must be uncompressed")
            manifest = output / "AndroidManifest.xml"
            manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.ermao.library" split="{feature}" android:isFeatureSplit="true"
    android:versionCode="{code}" android:versionName="{version}">
    <uses-sdk android:minSdkVersion="{min_sdk}" android:targetSdkVersion="{target_sdk}" />
    <application android:hasCode="false" />
</manifest>''')
            run(
                [
                    tools / "aapt2",
                    "link",
                    "--manifest",
                    manifest,
                    "-I",
                    platform,
                    "-o",
                    output / f"{feature}.apk",
                ],
                check=True,
            )
        for part in ["base", *ENGINES]:
            with ZipFile(output / f"{part}.apk", "a") as target:
                for entry in files:
                    if destination(entry.filename) == part:
                        data = original.read(entry)
                        # Discard original zipalign padding. Each APK is realigned separately.
                        entry.extra = b""
                        target.writestr(entry, data)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    for option in ("apk", "output", "tools", "platform"):
        parser.add_argument(option, type=Path)
    parser.add_argument("version")
    for option in ("code", "min_sdk", "target_sdk"):
        parser.add_argument(option, type=int)
    split_apk(**vars(parser.parse_args()))
