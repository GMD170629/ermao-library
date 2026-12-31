export function androidFiles(tag, code) {
  const prefix = `ermao-library-${tag}-android`;
  return { base: `${prefix}.apk`, ocr: `${prefix}-ocr-${code}.apk`, translate: `${prefix}-translate-${code}.apk` };
}

// Old releases with just the original APK cannot provide on-demand components.
export function androidPackages(tag, names) {
  const prefix = `ermao-library-${tag}-android`;
  const parts = names.filter(name => name.startsWith(`${prefix}-`) && name.endsWith('.apk'));
  if (!parts.length) return null;
  const code = parts[0].slice(prefix.length).match(/^-(?:ocr|translate)-([1-9]\d{0,9})\.apk$/)?.[1];
  if (!code || +code > 2100000000) throw Error('Invalid Android component version');
  const files = androidFiles(tag, code);
  if (parts.length !== 2 || !Object.values(files).every(name => names.includes(name))) {
    throw Error('Incomplete Android component set');
  }
  return { code: +code, files };
}

export function androidFeedEntry(release) {
  const bundles = androidPackages(release.tagName, release.assets.map(item => item.name));
  if (!bundles) return {};
  const android = { code: bundles.code };
  for (const [kind, name] of Object.entries(bundles.files)) {
    const asset = release.assets.find(item => item.name === name);
    if (asset.state !== 'uploaded' || !Number.isSafeInteger(asset.size) || asset.size <= 0 ||
        asset.size > 512 * 1024 * 1024 || !/^sha256:[a-f0-9]{64}$/.test(asset.digest)) {
      throw Error('Invalid published Android package');
    }
    android[kind] = { size: asset.size, sha256: asset.digest.slice(7) };
  }
  return { android };
}
