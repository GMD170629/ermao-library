from __future__ import annotations

import copy
import hashlib
import importlib.util
import json
import sys
import unittest
from pathlib import Path
from types import ModuleType

ROOT = Path(__file__).resolve().parents[3]
CONTRACT_ROOT = ROOT / "packages/reader-contracts"


def load_module(path: Path, name: str) -> ModuleType:
    specification = importlib.util.spec_from_file_location(name, path)
    if specification is None or specification.loader is None:
        raise RuntimeError(f"cannot load {path}")
    module = importlib.util.module_from_spec(specification)
    sys.modules[name] = module
    api_root = ROOT / "apps/api-python"
    original_sys_path = sys.path.copy()
    try:
        if path.is_relative_to(api_root):
            sys.path.insert(0, str(api_root))
        specification.loader.exec_module(module)
    finally:
        sys.path[:] = original_sys_path
    return module


class ReaderSafetyPolicyContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.generator = load_module(
            CONTRACT_ROOT / "generate-reader-safety-policy.py",
            "reader_safety_policy_generator_test",
        )
        cls.source = json.loads(
            (CONTRACT_ROOT / "reader-safety-policy.json").read_text(encoding="utf-8")
        )
        cls.policy = cls.generator.validate_policy(cls.source)
        cls.digest = cls.generator.policy_digest(cls.policy)

    def test_canonical_digest_is_order_independent(self) -> None:
        reordered = dict(reversed(tuple(self.source.items())))
        self.assertEqual(self.digest, self.generator.policy_digest(reordered))
        self.assertEqual(self.digest, self.source["policyDigest"])
        self.assertEqual(64, len(self.digest))

    def test_stale_source_digest_is_rejected(self) -> None:
        stale = copy.deepcopy(self.source)
        stale["policyDigest"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "digest is stale"):
            self.generator.validate_policy(stale)

    def test_future_policy_version_validates_and_generates_bindings(self) -> None:
        future = copy.deepcopy(self.source)
        future["policyVersion"] = 7
        future["policyDigest"] = self.generator.policy_digest(future)

        validated = self.generator.validate_policy(future)

        self.assertEqual(7, validated["policyVersion"])
        self.assertIn(
            "READER_SAFETY_POLICY_VERSION = 7 as const",
            self.generator.render_typescript(validated, future["policyDigest"]),
        )
        self.assertIn(
            "const val policyVersion: Int = 7",
            self.generator.render_kotlin(validated, future["policyDigest"]),
        )
        self.assertIn(
            "READER_SAFETY_POLICY_VERSION: Final = 7",
            self.generator.render_python(validated, future["policyDigest"]),
        )

    def test_required_formats_and_mime_are_exact(self) -> None:
        formats = {entry["id"]: entry for entry in self.policy["formats"]}
        self.assertNotIn("KINDLE", formats)
        self.assertEqual("application/epub+zip", formats["EPUB"]["canonicalMimeType"])
        self.assertEqual(
            "application/x-mobipocket-ebook", formats["MOBI"]["canonicalMimeType"]
        )
        self.assertEqual(
            "application/vnd.amazon.ebook", formats["AZW3"]["canonicalMimeType"]
        )
        for name, mime in (("CB7", "application/x-cb7"), ("7Z", "application/x-7z-compressed")):
            with self.subTest(format=name):
                self.assertEqual("COMIC", formats[name]["morphology"])
                self.assertEqual("STREAM", formats[name]["deliveryMode"])
                self.assertEqual(f".{name.lower()}", formats[name]["extension"])
                self.assertEqual(mime, formats[name]["canonicalMimeType"])
                self.assertIn("application/x-7z-compressed", formats[name]["acceptedMimeTypes"])
                self.assertEqual(["BACKEND", "WEB", "ANDROID", "IOS"], formats[name]["requiredConsumers"])
        self.assertEqual([], formats["IMAGE_DIR"]["acceptedMimeTypes"])
        self.assertEqual(
            ["BACKEND", "WEB", "ANDROID", "IOS"],
            formats["AUDIO"]["requiredConsumers"],
        )
        comic = self.policy["profiles"]["comic"]
        self.assertEqual(
            {
                ".jpg": "image/jpeg",
                ".jpeg": "image/jpeg",
                ".png": "image/png",
                ".gif": "image/gif",
                ".webp": "image/webp",
                ".avif": "image/avif",
                ".heic": "image/heic",
                ".heif": "image/heif",
            },
            comic["pageMimeTypesByExtension"],
        )
        self.assertEqual(
            set(comic["allowedPageMimeTypes"]),
            set(comic["pageMimeTypesByExtension"].values()),
        )
        self.assertEqual(
            {
                "image/jpeg": ".jpg",
                "image/png": ".png",
                "image/gif": ".gif",
                "image/webp": ".webp",
                "image/avif": ".avif",
                "image/heic": ".heic",
                "image/heif": ".heif",
            },
            self.policy["profiles"]["reflowable"]["embeddedImageExtensionsByMimeType"],
        )

    def test_platform_and_engine_failures_are_generated_separately(self) -> None:
        self.assertEqual(
            {
                "ENGINE_POLICY_ALGORITHM_UNSUPPORTED",
                "PLATFORM_POLICY_ALGORITHM_UNSUPPORTED",
            },
            set(self.policy["implementationFailureCodes"]),
        )

    def test_pdf_engine_and_transport_limits_are_distinct(self) -> None:
        pdf = self.policy["profiles"]["pdf"]
        self.assertEqual("SOURCE_LENGTH", pdf["engineRequestLimit"])
        self.assertEqual("MATERIALIZE_VERIFIED_ORIGINAL", pdf["largeRequestAction"])
        self.assertFalse(pdf["allowWholeResponseFallback"])
        self.assertEqual(1 * 1024**2, self.policy["budgets"]["pdfRangeRequestMaxBytes"])
        self.assertEqual(
            8 * 1024**2, self.policy["budgets"]["pdfRangeMemoryCacheMaxBytes"]
        )
        range_rule = next(
            rule for rule in self.policy["rules"] if rule["id"] == "PDF.RANGE_PROTOCOL"
        )
        self.assertIn("profiles.pdf.engineRequestLimit", range_rule["parameterRefs"])
        self.assertIn("profiles.pdf.largeRequestAction", range_rule["parameterRefs"])

    def test_budget_boundaries_and_rule_ownership(self) -> None:
        budgets = self.policy["budgets"]
        self.assertEqual(2 * 1024**3, budgets["originalMaxBytes"])
        self.assertEqual(10_000, budgets["archiveEntryMaxCount"])
        self.assertEqual(20_000, budgets["pdfPageMaxCount"])
        self.assertEqual(10_000, budgets["comicPageMaxCount"])
        references = {
            reference.removeprefix("budgets.")
            for rule in self.policy["rules"]
            for reference in rule["parameterRefs"]
            if reference.startswith("budgets.")
        }
        self.assertEqual(set(budgets), references)

    def test_web_backend_quotas_only_gate_new_imports(self) -> None:
        rules = {rule["id"]: rule for rule in self.policy["rules"]}
        operational_rules = {
            "COMMON.PARSER_SNAPSHOT_MEMORY",
            "PDF.RENDER_BUDGET",
            "PDF.RANGE_PROTOCOL",
        }
        for rule in self.policy["rules"]:
            if (
                rule["classification"] == "RESOURCE_LIMIT"
                and rule["id"] not in operational_rules | {"IMPORT.SOURCE_MAX_BYTES"}
            ):
                self.assertEqual(["ANDROID", "IOS"], rule["requiredConsumers"])
        admission = rules["IMPORT.SOURCE_MAX_BYTES"]
        self.assertEqual(["BACKEND"], admission["requiredConsumers"])
        self.assertEqual("IMPORT_FILE_TOO_LARGE", admission["errorCode"])
        self.assertEqual(["budgets.originalMaxBytes"], admission["parameterRefs"])
        retention = rules["COMMON.PARSER_SNAPSHOT_MEMORY"]
        for action in ("action", "isolatedAction", "optionalResourceAction"):
            self.assertEqual("ALLOW", retention[action])
        self.assertIsNone(retention["errorCode"])
        self.assertNotIn(
            "budgets.pdfPageMaxCount", rules["PDF.PAGE_VALIDITY"]["parameterRefs"]
        )
        self.assertFalse(
            any(
                reference.startswith("budgets.")
                for reference in rules["AUDIO.TRACK_AND_CHAPTER_VALIDITY"]["parameterRefs"]
            )
        )

    def test_standard_doctype_is_allowed_without_external_resolution(self) -> None:
        profile = self.policy["profiles"]["reflowable"]
        self.assertEqual("ALLOW", self.policy["defaultAction"])
        self.assertNotIn("safeDoctypes", profile)
        self.assertNotIn("rejectInternalSubset", profile)
        self.assertNotIn("rejectCustomEntities", profile)
        self.assertFalse(profile["externalDtdResolution"])
        self.assertEqual(
            "BOUNDED_EXPANSION", profile["xmlPreparation"]["internalTextEntityAction"]
        )
        self.assertEqual(
            "LITERALIZE_REFERENCE", profile["xmlPreparation"]["externalEntityAction"]
        )
        self.assertEqual(["style"], profile["cssTextElements"])
        descriptors = {
            (
                tuple(descriptor["elements"]),
                descriptor["attribute"],
                descriptor["syntax"],
                descriptor["purpose"],
            )
            for descriptor in profile["uriAttributePolicies"]
        }
        self.assertIn((("*",), "style", "CSS", "SUBRESOURCE"), descriptors)
        self.assertIn((("*",), "srcset", "SRCSET", "SUBRESOURCE"), descriptors)
        self.assertIn((("a", "area"), "href", "SCALAR", "USER_NAVIGATION"), descriptors)
        self.assertIn(
            (("a", "area"), "ping", "SPACE_SEPARATED", "ALWAYS_REMOVE"),
            descriptors,
        )

    def test_normalization_v5_projection_uses_canonical_semantic_hash(self) -> None:
        fixture_root = CONTRACT_ROOT / "fixtures/normalization-v5"
        projection = json.loads(
            (fixture_root / "projection.json").read_text(encoding="utf-8")
        )
        expected = (
            "sha256:"
            + hashlib.sha256(
                self.generator.canonical_json(projection).encode("utf-8")
            ).hexdigest()
        )
        self.assertEqual(
            expected,
            (fixture_root / "projection.sha256").read_text(encoding="utf-8").strip(),
        )
        self.generator.validate_normalization_v5_fixture(
            policy=self.policy, digest=self.digest
        )

    def test_fixture_manifest_is_bound_to_policy_and_content(self) -> None:
        manifest = json.loads(
            (CONTRACT_ROOT / "fixtures/reader-safety-v2/manifest.json").read_text(
                encoding="utf-8"
            )
        )
        validated = self.generator.validate_fixture_manifest(
            manifest, policy=self.policy, digest=self.digest
        )
        self.assertEqual(self.digest, validated["policyDigest"])
        self.assertGreaterEqual(len(validated["cases"]), 59)
        self.assertEqual(
            {rule["id"] for rule in self.policy["rules"]},
            {case["expected"]["terminalRuleId"] for case in validated["cases"]},
        )
        case_ids = {case["id"] for case in validated["cases"]}
        self.assertIn("safe-xhtml-11-http", case_ids)
        self.assertIn("xml-external-entity", case_ids)
        self.assertIn("comic-page-count-over-limit", case_ids)

        incomplete_consumers = copy.deepcopy(manifest)
        incomplete_consumers["cases"][0]["requiredConsumers"].pop()
        with self.assertRaisesRegex(ValueError, "exact consumer obligations"):
            self.generator.validate_fixture_manifest(
                incomplete_consumers,
                policy=self.policy,
                digest=self.digest,
            )

    def test_semantically_invalid_variants_are_rejected(self) -> None:
        kindle = copy.deepcopy(self.source)
        kindle["formats"][0]["id"] = "KINDLE"
        with self.assertRaisesRegex(ValueError, "invalid"):
            self.generator.validate_policy(kindle)

        missing_budget_owner = copy.deepcopy(self.source)
        missing_budget_owner["budgets"]["orphanBudget"] = 1
        with self.assertRaisesRegex(ValueError, "unreferenced"):
            self.generator.validate_policy(missing_budget_owner)

        missing_error = copy.deepcopy(self.source)
        target = next(
            rule
            for rule in missing_error["rules"]
            if rule["id"] == "REFLOWABLE.REJECT_XML_ENTITY"
        )
        target["errorCode"] = None
        with self.assertRaisesRegex(ValueError, "requires an error code"):
            self.generator.validate_policy(missing_error)

    def test_generated_bindings_match_source(self) -> None:
        expected = {
            self.generator.TS_TARGET: self.generator.render_typescript(
                self.policy, self.digest
            ),
            self.generator.KT_TARGET: self.generator.render_kotlin(
                self.policy, self.digest
            ),
            self.generator.PY_TARGET: self.generator.render_python(
                self.policy, self.digest
            ),
            self.generator.C_TARGET: self.generator.render_c(self.policy, self.digest),
        }
        for path, content in expected.items():
            with self.subTest(path=path):
                self.assertEqual(content, path.read_text(encoding="utf-8"))

    def test_generated_python_api_is_typed_and_immutable(self) -> None:
        generated = load_module(
            self.generator.PY_TARGET, "reader_safety_policy_generated_test"
        )
        azw3 = generated.require_reader_safety_format_policy("azw3")
        self.assertEqual(generated.ReaderSafetyFormat.AZW3, azw3.id)
        self.assertIn("application/vnd.amazon.ebook", azw3.accepted_mime_types)
        self.assertEqual(
            2 * 1024**3,
            generated.reader_safety_budget(
                generated.ReaderSafetyBudgetName.ORIGINAL_MAX_BYTES
            ),
        )
        rule = generated.reader_safety_rule(
            generated.ReaderSafetyRuleId.REFLOWABLE_REJECT_XML_ENTITY
        )
        self.assertEqual(generated.ReaderSafetyAction.REJECT_PUBLICATION, rule.action)
        self.assertEqual(
            "REMOVE_PARSER_DEPENDENCY",
            generated.READER_SAFETY_REFLOWABLE_PROFILE.xml_preparation[
                "declarationAction"
            ],
        )
        self.assertEqual(
            160,
            generated.READER_SAFETY_REFLOWABLE_PROFILE.named_entity_codepoints["nbsp"],
        )
        self.assertEqual(
            "audio/mpeg",
            generated.READER_SAFETY_AUDIO_PROFILE.container_mime_types[".mp3"],
        )
        self.assertEqual(
            "image/jpeg", generated.reader_safety_comic_page_mime_type(".JPG")
        )
        self.assertEqual(
            ".jpg", generated.reader_safety_fb2_embedded_image_extension("IMAGE/JPEG")
        )
        self.assertIn(
            generated.ReaderSafetyErrorCode.PLATFORM_POLICY_ALGORITHM_UNSUPPORTED,
            generated.READER_SAFETY_IMPLEMENTATION_FAILURE_CODES,
        )
        self.assertEqual(
            generated.ReaderSafetyUriPurpose.SUBRESOURCE,
            next(
                descriptor.purpose
                for descriptor in generated.READER_SAFETY_REFLOWABLE_PROFILE.uri_attribute_policies
                if descriptor.attribute == "style"
            ),
        )
        with self.assertRaises(TypeError):
            generated.READER_SAFETY_AUDIO_PROFILE.container_mime_types[".new"] = (
                "audio/new"
            )
        with self.assertRaises(TypeError):
            generated.READER_SAFETY_REFLOWABLE_PROFILE.named_entity_codepoints[
                "custom"
            ] = 1

    def test_unified_decision_distinguishes_isolation_integrity_limits_and_missing_defenses(
        self,
    ) -> None:
        generated = load_module(self.generator.PY_TARGET, "reader_safety_decision_test")

        def decide(
            rule_id: str | None,
            *,
            role: str = "PUBLICATION",
            isolate: bool = False,
            defense: bool = True,
        ):
            facts = (
                ()
                if rule_id is None
                else (
                    generated.reader_safety_rule(
                        generated.ReaderSafetyRuleId(rule_id)
                    ).trigger,
                )
            )
            return generated.evaluate_reader_safety(
                generated.ReaderSafetyDecisionContext(
                    format=generated.ReaderSafetyFormat.EPUB,
                    resource_role=generated.ReaderSafetyResourceRole(role),
                    facts=facts,
                    enforcement_available=defense,
                    can_isolate=isolate,
                )
            )[0]

        self.assertEqual("ALLOW", decide(None).action)
        unavailable = decide(None, defense=False)
        self.assertEqual("IMPLEMENTATION", unavailable.classification)
        self.assertEqual(
            "PLATFORM_POLICY_ALGORITHM_UNSUPPORTED", unavailable.error_code
        )
        unsafe = decide("REFLOWABLE.REJECT_XML_ENTITY")
        self.assertEqual("SECURITY", unsafe.classification)
        self.assertEqual("REJECT_PUBLICATION", unsafe.action)
        isolated = decide("REFLOWABLE.REJECT_XML_ENTITY", isolate=True)
        self.assertEqual(
            ("SANITIZE", "RESOURCE", None),
            (isolated.action, isolated.scope, isolated.error_code),
        )
        optional = decide("EPUB.RESOURCE_INTEGRITY", role="OPTIONAL_RESOURCE")
        self.assertEqual(
            ("BLOCK_RESOURCE", "INTEGRITY"), (optional.action, optional.classification)
        )
        required = decide("EPUB.RESOURCE_INTEGRITY", role="READING_ORDER")
        self.assertEqual(
            ("REJECT_PUBLICATION", "INTEGRITY"),
            (required.action, required.classification),
        )
        capacity = decide(
            "COMMON.ORIGINAL_MAX_BYTES", role="OPTIONAL_RESOURCE", isolate=True
        )
        self.assertEqual(
            ("REJECT_PUBLICATION", "RESOURCE_LIMIT"),
            (capacity.action, capacity.classification),
        )

    def test_policy_v4_preserves_every_existing_capacity_value(self) -> None:
        historical = json.loads(
            (CONTRACT_ROOT / "fixtures/reader-safety-v1/manifest.json").read_text(
                encoding="utf-8"
            )
        )
        self.assertLess(historical["policyVersion"], self.policy["policyVersion"])
        for case in historical["cases"]:
            if case["id"].endswith(("at-limit", "over-limit")):
                current = json.loads(
                    (
                        CONTRACT_ROOT / "fixtures/reader-safety-v2/manifest.json"
                    ).read_text(encoding="utf-8")
                )
                migrated = next(
                    candidate
                    for candidate in current["cases"]
                    if candidate["id"] == case["id"]
                )
                self.assertEqual(case["input"], migrated["input"])
                self.assertEqual(
                    case["expected"]["action"], migrated["expected"]["action"]
                )


if __name__ == "__main__":
    unittest.main()
