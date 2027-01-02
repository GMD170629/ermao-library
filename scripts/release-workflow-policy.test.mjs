import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const releaseWorkflow = readFileSync('.github/workflows/fnos-package.yml', 'utf8');
const local = readFileSync('scripts/local-quality.sh', 'utf8');
const maintenanceWorkflow = readFileSync('.github/workflows/sync-release-notes.yml', 'utf8');
const dockerPublisher = readFileSync('scripts/publish-docker-hub.sh', 'utf8');
const unifiedAppStartup = readFileSync('scripts/start-unified-app.sh', 'utf8');
const job = name => releaseWorkflow.split(`\n  ${name}:`)[1].split(/\n  [a-z][\w-]*:/)[0];
const gitAttributes = readFileSync('.gitattributes', 'utf8');

test('repository text normalization protects container entrypoints', () => {
  assert.doesNotMatch(unifiedAppStartup, /\r/u);
  assert.match(gitAttributes, /^\* text=auto eol=lf$/mu);
});

test('formal publishing has no generated-note or manual-release bypass', () => {
  assert.doesNotMatch(releaseWorkflow, /--generate-notes/u);
  assert.doesNotMatch(releaseWorkflow, /publish_release/u);
  assert.match(releaseWorkflow, /if: github\.ref_type == 'tag'/u);
  assert.match(local, /args\+=\(--tag "\$1"\)/);
  assert.match(local, /node scripts\/validate-release-notes\.mjs/);
});

test('Draft Release publication and release-feed updates have a strict order', () => {
  const draft = releaseWorkflow.indexOf('Prepare strict bilingual Draft Release');
  const upload = releaseWorkflow.indexOf('Upload complete APK and fnOS bundle to Draft Release');
  const publish = releaseWorkflow.indexOf('Verify and publish strict bilingual Release');
  const feed = releaseWorkflow.indexOf('Publish verified release feed');
  const components = releaseWorkflow.indexOf('node scripts/android-components.mjs dist/android');
  assert.ok(components >= 0 && components < draft && draft < upload);
  assert.ok(releaseWorkflow.includes('assets+=("$base" "$base.sha256")'));
  assert.doesNotMatch(job('publish'), /dist\/android\/\*/);
  assert.ok(upload < publish);
  assert.ok(publish < feed);
  assert.match(releaseWorkflow, /gh release edit "\$RELEASE_TAG" --draft=false/u);
  assert.match(releaseWorkflow, /Release body differs from the authoritative bilingual release note/u);
});

test('stable releases gate selected mobile checks before image promotion', () => {
  const packageJob = releaseWorkflow.split('\n  package:')[1].split('\n  publish:')[0];
  const publishJob = releaseWorkflow.split('\n  publish:')[1];
  assert.match(job('android-package'), /needs: \[prepare, mobile-release\]/);
  assert.match(releaseWorkflow, /uses: \.\/\.github\/workflows\/mobile.yml/);
  assert.doesNotMatch(releaseWorkflow, /run_full_android_regression/);
  assert.match(job('android-package'), /sign-android-apk.sh unsigned-android dist\/android stable/);
  assert.match(publishJob, /assets=\(dist\/fnos\/\*\.fpk dist\/fnos\/\*\.sha256\)/);
  assert.match(publishJob, /if \[\[ "\$BUILD_ANDROID" == 'true' \]\]/);
  const verify = publishJob.indexOf('"$RUNNER_TEMP/release-assets.json"\n');
  const promote = publishJob.indexOf('Promote verified release Docker image');
  const publish = publishJob.indexOf('Verify and publish strict bilingual Release');
  assert.ok(verify > 0 && verify < promote && promote < publish);
});

test('maintenance synchronization edits published history but cannot create or publish Releases', () => {
  assert.doesNotMatch(maintenanceWorkflow, /gh release create/u);
  assert.doesNotMatch(maintenanceWorkflow, /--draft=false/u);
  assert.doesNotMatch(maintenanceWorkflow, /<<['"]?NODE/u);
  assert.match(maintenanceWorkflow, /if \[\[ "\$is_draft" != 'false' \]\]/u);
  assert.match(maintenanceWorkflow, /gh release edit "\$release_tag".*--notes-file/u);
  assert.match(maintenanceWorkflow, /replace\(\/\\n\*\$\/, "\\n"\)/u);
  assert.match(maintenanceWorkflow, /release-feed/u);
});

test('Release body verification ignores only transport-added trailing newlines', () => {
  const strictTrailingNewlineNormalizers =
    releaseWorkflow.match(/replace\(\/\\n\*\$\/, '\\n'\)/gu) ?? [];
  assert.equal(strictTrailingNewlineNormalizers.length, 2);
});

test('the standalone Docker publisher always validates release metadata', () => {
  assert.match(dockerPublisher, /pnpm release:validate/u);
  assert.match(dockerPublisher, /VERSION_TAG.*v\$\{APP_VERSION\}/u);
});

test('develop pushes publish only the isolated develop image channel', () => {
  assert.match(releaseWorkflow, /branches:\s+- prod\s+- develop/u);
  const developJob = job('publish-develop-image');

  assert.ok(developJob, 'the develop image publishing job must exist');
  assert.match(developJob, /if: github\.ref == 'refs\/heads\/develop'/u);
  assert.match(developJob, /needs: prepare/u);
  assert.match(developJob, /platforms: linux\/amd64(?:\r?\n)/u);
  assert.doesNotMatch(developJob, /linux\/arm64/u);
  assert.match(developJob, /tags: gamersgu\/shuku-starship-web:develop/u);
  assert.doesNotMatch(developJob, /shuku-starship-web:(?:prod|latest)/u);
  assert.match(job('server-package'), /needs: prepare/);
  assert.match(job('server-package'), /if: github.ref_type == 'tag'/);
});

test('stable Android selection replaces historical exceptions and guards the entire APK chain', () => {
  const mobileJob = releaseWorkflow.split('\n  mobile-release:')[1].split('\n  package:')[0];
  const packageJob = releaseWorkflow.split('\n  package:')[1].split('\n  publish:')[0];
  assert.match(mobileJob, /outputs.build_android == 'true'/);
  assert.match(mobileJob, /build_android: true/);
  assert.doesNotMatch(releaseWorkflow, /1\.0\.3|1\.0\.4|1\.1\.0|1\.2\.0/);
  assert.match(packageJob, /outputs.build_android == 'false'/);
  assert.match(packageJob, /needs.mobile-release.result == 'skipped' && needs.android-package.result == 'skipped'/);
  assert.match(packageJob, /outputs.build_android == 'true' && needs.mobile-release.result == 'success'/);
  for (const name of ['Download checked stable Android APK', 'Set up JDK for stable signing', 'Set up Android SDK for stable signing', 'Install signing tools', 'Sign and verify stable Android APK']) {
    assert.ok(job('android-package').includes(`- name: ${name}\n        if: needs.prepare.outputs.build_android == 'true'`));
  }
});

test('authorized publication uses the exact build artifact and image digest without rebuilding', () => {
  const packageJob = releaseWorkflow.split('\n  package:')[1].split('\n  publish:')[0];
  const publishJob = releaseWorkflow.split('\n  publish:')[1];
  assert.match(packageJob, /bundle_id: \$\{\{ steps.bundle.outputs.artifact-id \}\}/);
  assert.match(job('server-package'), /image_digest: \$\{\{ steps.release_image.outputs.digest \}\}/);
  assert.match(job('server-package'), /value=release-\$\{\{ github.sha \}\}-\$\{\{ github.run_id \}\}-\$\{\{ github.run_attempt \}\}/);
  assert.doesNotMatch(packageJob, /gh release (create|upload|edit)|imagetools create/);
  assert.match(publishJob, /needs: \[prepare, package\]/);
  assert.match(publishJob, /!cancelled\(\) && needs.prepare.result == 'success' && needs.package.result == 'success'/);
  assert.doesNotMatch(publishJob, /environment:/);
  assert.match(publishJob, /artifact-ids: \$\{\{ needs.package.outputs.bundle_id \}\}/);
  assert.match(publishJob, /merge-multiple: true/);
  assert.match(publishJob, /IMAGE_DIGEST: \$\{\{ needs.package.outputs.image_digest \}\}/);
  assert.match(publishJob, /shuku-starship-web@\$IMAGE_DIGEST/);
  assert.doesNotMatch(publishJob, /build-push-action|sign-android-apk|sdkmanager|pytest|pnpm|build-fnos-package/);
  assert.ok(publishJob.indexOf('Verify downloaded release bundle') < publishJob.indexOf('gh release upload'));
  assert.match(local, /node scripts\/validate-release-source.mjs/);
  assert.match(releaseWorkflow, /cancel-in-progress: false/);
});


test('protocol 2 assets build offline per architecture before collision-checked merge', () => {
  const packaging = readFileSync(new URL('./build-release-app-packages.sh', import.meta.url), 'utf8');
  assert.match(packaging, /--network none --platform/);
  assert.match(packaging, /--python \/tmp\/package-tools\/bin\/python --no-index --no-deps --no-build/);
  assert.match(packaging, /\/tmp\/package-tools\/bin\/python \/opt\/shuku-image\/scripts\/build-application-package.py/);
  assert.match(packaging, /--dependency-seed/);
  assert.match(packaging, /--fixed-environment.*--verify/);
  assert.match(packaging, /--merge/);
  assert.ok(releaseWorkflow.indexOf('Verify and publish strict bilingual Release') < releaseWorkflow.indexOf('Publish verified release feed'));
  assert.match(maintenanceWorkflow, /assemble-release-feed.mjs/);
});


test('backend installation tests use the production uv version and report its executable', () => {
  assert.match(local, /command -v uv\nuv --version/);
  assert.ok(local.includes('0\\.11\\.29'));
  assert.match(local, /command -v ffmpeg/);
  const pytest = local.search(/uv run --extra dev --locked pytest -q -n \d+ --dist=load .*--durations=\d+\n/);
  assert.ok(local.indexOf('ctest --test-dir') > 0 && local.indexOf('ctest --test-dir') < pytest);
  assert.ok(local.indexOf('command -v ffmpeg') < pytest);
});

test('quality checks run locally and do not reappear in build jobs', () => {
  for (const step of ['lint', 'typecheck', 'test', 'i18n:check', 'build', 'conformance:reader-safety']) {
    assert.ok(local.includes('pnpm --filter @shuku/web ' + step));
  }
  const container = readFileSync('scripts/local-container-check.sh', 'utf8');
  assert.match(local, /bash scripts\/local-container-check\.sh/);
  for (const step of ['--fault-boundaries-only', '--update-boundaries']) assert.ok(container.includes(step));
  assert.match(container, /smoke-container-runtime\.py --image "\$image" &/);
  for (const pid of ['fault_pid', 'startup_pid']) assert.ok(container.includes('wait "$' + pid + '"'));
  for (const step of ['FNOS_VALIDATE_ONLY=true', 'test_container_install.py']) {
    assert.ok(local.includes(step));
  }
  for (const workflow of [releaseWorkflow, maintenanceWorkflow]) {
    assert.doesNotMatch(workflow, /node --test|unittest|pytest|smoke-container-runtime|startup-acceptance|backend-tests|mobile-contracts|pnpm --filter|pull_request:/);
  }
});

test('GHCR artifacts are anonymously verified before stable publication and stay out of Releases', () => {
  const publish = releaseWorkflow.split('\n  publish:')[1];
  assert.match(publish, /packages: write/);
  assert.match(publish, /version: 1\.3\.0/);
  assert.ok(publish.indexOf('node scripts/ghcr-updates.mjs') < publish.indexOf('Promote verified release Docker image'));
  assert.doesNotMatch(publish, /gh release upload[^\n]*dist\/application/);
});

test('explicit quick mode gates every image build, installer and promotion in the shared workflow', () => {
  const packageJob = releaseWorkflow.split('\n  package:')[1].split('\n  publish:')[0];
  for (const name of ['Build and push release Docker image', 'Build fnOS package', 'Hash fnOS packages']) {
    assert.ok(job('server-package').includes(`- name: ${name}\n        if: needs.prepare.outputs.release_mode != 'code-only'`), name);
  }
  for (const job of ['publish-develop-image', 'publish-prod-image', 'mobile-release']) {
    const text = releaseWorkflow.split(`\n  ${job}:`)[1].split(/\n  [a-z][\w-]*:/)[0];
    assert.match(text, /if: .*needs.prepare.outputs.release_mode != 'code-only'/);
  }
  const publish = releaseWorkflow.split('\n  publish:')[1];
  assert.match(publish, /- name: Promote verified release Docker image\n        if: .*release_mode != 'code-only'/);
  assert.match(publish, /- name: Upload complete APK and fnOS bundle to Draft Release\n        if: .*release_mode != 'code-only'/);
  assert.doesNotMatch(packageJob, /accept_container_update|candidate browser|prior-application/);
  assert.match(packageJob, /Validate complete release bundle/);
});

test('system release checkout never initializes the unrelated Wiki submodule', () => {
  assert.doesNotMatch(releaseWorkflow, /submodules:|submodule update/);
  const packaging = readFileSync(new URL('./build-release-app-packages.sh', import.meta.url), 'utf8');
  assert.doesNotMatch(packaging, /--recurse-submodules/);
  assert.match(packaging, /name == 'ermao-library\.wiki'/);
});


test('assembly requires every selected build and signature', () => {
  assert.match(job('server-package'), /needs: prepare/);
  assert.match(local, /has_migrations=true[\s\S]*?test_book_task_shape_migration\.py/u);
  assert.match(job('package'), /artifact-ids: \$\{\{ needs.server-package.outputs.artifact_id \}\}/);
  assert.match(job('package'), /artifact-ids: \$\{\{ needs.android-package.outputs.artifact_id \}\}/);
  assert.match(job('android-package'), /artifact-ids: \$\{\{ needs.mobile-release.outputs.stable_artifact_id \}\}/);
  // Evaluate the actual, bounded job condition with all Actions result states.
  const condition = job('package').match(/if: >-\s+\$\{\{([\s\S]*?)\}\}/)[1];
  const permitted = ({ android = false, mode = 'full', cancelled = false, results = {} } = {}) => {
    const needs = Object.fromEntries(['prepare', 'server-package', 'mobile-release', 'android-package'].map(name => [name, { result: 'success' }]));
    needs.prepare.outputs = { build_android: String(android), release_mode: mode };
    if (!android) for (const name of ['mobile-release', 'android-package']) needs[name].result = 'skipped';
    for (const [name, result] of Object.entries(results)) needs[name].result = result;
    const expression = condition.replace(/needs\.([\w-]+)/g, (_, name) => `needs[${JSON.stringify(name)}]`);
    return Function('needs', 'github', 'cancelled', `return (${expression});`)(needs, { ref_type: 'tag' }, () => cancelled);
  };
  assert.equal(permitted(), true);
  assert.equal(permitted({ android: true }), true);
  assert.equal(permitted({ mode: 'code-only' }), true);
  assert.equal(permitted({ cancelled: true }), false);
  for (const android of [false, true]) {
    for (const name of ['prepare', 'server-package', ...(android ? ['mobile-release', 'android-package'] : [])]) {
      for (const result of ['failure', 'cancelled', 'skipped']) assert.equal(permitted({ android, results: { [name]: result } }), false, `${name}: ${result}`);
    }
  }
  assert.equal(permitted({ results: { 'mobile-release': 'success' } }), false);
});
