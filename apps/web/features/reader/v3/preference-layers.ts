import {
  READER_SETTINGS_CATALOG, normalizeReaderPreferences, resetReaderPreferences, type ReaderPreferences
} from '@shuku/reader-core';

const groups = READER_SETTINGS_CATALOG.preferenceGroups;
const paths = Object.values(groups).flat();
const library = new Set<string>(groups.library);
export type PreferenceScope = typeof READER_SETTINGS_CATALOG.optionGroups.READER_PREFERENCE_SCOPES[number]['value'];
export type DeviceGroup = Exclude<keyof typeof groups, 'library'>;
export type Fields = Record<string, unknown>;
type Overlay = { values: Fields; changes: Fields };
type Screen = { values: Fields; independent: DeviceGroup[] };
export type CloudPreferences = { defaults: Fields | null; book: Fields | null };

export type PreferenceArchive = {
  enabled: boolean;
  files: boolean;
  transferred: string[];
  libraryIds: Record<string, string[]>;
  changes: Fields;
  books: Record<string, Overlay>;
  screens: Record<string, Screen>;
};

export function emptyArchive(): PreferenceArchive {
  return { enabled: false, files: false, transferred: [], libraryIds: {}, changes: {}, books: {}, screens: {} };
}

export function fields(preferences: ReaderPreferences): Fields {
  return Object.fromEntries(paths.map((path) => [path, path.split('.').reduce<unknown>(
    (value, name) => (value as Fields)[name], preferences
  )]));
}

export function apply(base: ReaderPreferences, ...layers: Fields[]): ReaderPreferences {
  const tree: Fields = {};
  const layer = Object.assign({}, ...layers) as Fields;
  for (const path of paths) {
    if (layer[path] == null) continue;
    const names = path.split('.');
    const key = names.pop()!;
    let node = tree;
    for (const name of names) node = (node[name] ??= {}) as Fields;
    node[key] = layer[path];
  }
  return normalizeReaderPreferences(tree, base);
}

function same(left: unknown, right: unknown) {
  return JSON.stringify(left) === JSON.stringify(right);
}

function removeLayer(layer: Fields, keys: string[], changes?: Fields) {
  for (const key of keys) {
    if (!Object.hasOwn(layer, key)) continue;
    delete layer[key];
    if (changes) changes[key] = null;
  }
}

function mergeChanges(remote: Fields, pending: Fields) {
  const merged = { ...remote };
  for (const [k, v] of Object.entries(pending)) {
    if (v === null) delete merged[k];
    else merged[k] = v;
  }
  return merged;
}

function acknowledge(changes: Fields, sent: Fields | null) {
  for (const [key, value] of Object.entries(sent ?? {})) {
    if (same(changes[key], value)) delete changes[key];
  }
}

function libraryItems(value: unknown): { id: string }[] {
  return Array.isArray(value) ? value.filter((item) => typeof item?.id === 'string') : [];
}

/** Only the account defaults and the sparse archive go to disk. Session state stays here. */
export class PreferenceLayers {
  private temporary: Fields = {};
  scope: PreferenceScope;

  constructor(
    public defaults: ReaderPreferences,
    public archive: PreferenceArchive,
    readonly bookId: string,
    public screen: string
  ) {
    // In older V6 archives independent controls included the screen-awake preference.
    for (const device of Object.values(archive.screens)) {
      if (device.independent.includes('controls') && !device.independent.includes('screen')
        && Object.hasOwn(device.values, 'interaction.keepScreenAwake') && !Object.hasOwn(device.values, 'epub.comfort.profiles')) {
        device.independent.push('screen');
      }
    }
    this.scope = this.hasBook ? 'book' : 'global';
  }

  private get device(): Screen {
    return this.archive.screens[this.screen] ??= { values: {}, independent: [] };
  }

  private get book(): Overlay {
    return this.archive.books[this.bookId] ??= { values: {}, changes: {} };
  }

  get hasBook() { return !!Object.keys(this.book.values).length; }
  get independent() { return this.device.independent; }
  get effective() { return apply(this.defaults, this.device.values, this.book.values, this.temporary); }
  get dirty() { return !!(Object.keys(this.archive.changes).length || Object.keys(this.book.changes).length); }

  edit(next: ReaderPreferences) {
    const before = fields(this.effective);
    const after = fields(next);
    const global: Fields = {};
    const bookChanges = this.archive.enabled ? this.book.changes : undefined;
    const changed = paths.filter((path) => !same(before[path], after[path]));
    // A selected image and its paper mode are inseparable across layer changes.
    if (changed.includes('epub.personal.paperImage') && !changed.includes('epub.personal.paper')) changed.push('epub.personal.paper');
    if (changed.includes('epub.personal.paper') && after['epub.personal.paper'] === 'image'
      && !changed.includes('epub.personal.paperImage')) changed.push('epub.personal.paperImage');
    for (const path of changed) {
      const value = after[path];
      if (!library.has(path)) {
        if (this.scope === 'session') {
          this.temporary[path] = value;
          continue;
        }
        delete this.temporary[path];
        if (this.scope === 'book') {
          this.book.values[path] = value;
          if (bookChanges) bookChanges[path] = value;
          continue;
        }
        removeLayer(this.book.values, [path], bookChanges);
        if (this.scope === 'device' || this.independent.some((key) => (groups[key] as readonly string[]).includes(path))) {
          this.device.values[path] = value;
          continue;
        }
        delete this.device.values[path];
      }
      global[path] = value;
    }
    // Hardware and speech preferences never enter a portable patch.
    this.defaults = apply(next, fields(this.defaults), global);
    if (this.archive.enabled) Object.assign(this.archive.changes, global);
  }

  independentGroup(group: DeviceGroup, enabled: boolean) {
    const screen = this.device;
    screen.independent = screen.independent.filter((id) => id !== group);
    if (enabled) {
      screen.independent.push(group);
      const inherited = fields(apply(this.defaults, screen.values));
      for (const path of groups[group]) screen.values[path] = inherited[path];
    } else removeLayer(screen.values, [...groups[group]]);
  }

  promote() {
    const current = fields(this.effective);
    this.defaults = apply(this.defaults, current);
    for (const path of Object.keys(this.device.values)) this.device.values[path] = current[path];
    if (this.archive.enabled) Object.assign(this.archive.changes, current);
    this.reset('book');
    this.reset('session');
    this.scope = 'global';
  }

  reset(target: PreferenceScope) {
    if (target === 'session') this.temporary = {};
    if (target === 'book') removeLayer(this.book.values, Object.keys(this.book.values),
      this.archive.enabled ? this.book.changes : undefined);
    if (target === 'device') delete this.archive.screens[this.screen];
    if (target === 'global') {
      const restored = fields(resetReaderPreferences(this.defaults));
      this.defaults = apply(this.defaults, restored);
      if (this.archive.enabled) Object.assign(this.archive.changes, restored);
    }
    if (target === this.scope) this.scope = this.hasBook ? 'book' : 'global';
  }

  sync(enabled: boolean, files: boolean) {
    this.archive.enabled = enabled;
    this.archive.files = enabled && files;
    if (!enabled) {
      this.archive.changes = {};
      for (const book of Object.values(this.archive.books)) book.changes = {};
    }
  }

  /** A missing record is seeded once. An empty object means another device explicitly reset it. */
  patch(remote?: CloudPreferences): CloudPreferences {
    const local = fields(this.defaults);
    const defaults = remote?.defaults === null ? local : { ...this.archive.changes };
    // A device joining the account may already have its own imports. Keep
    // newly imported items on both sides without resurrecting removed IDs.
    if (remote?.defaults) for (const path of library) {
      const known = new Set(this.archive.libraryIds[path]);
      const here = libraryItems(local[path]);
      const there = libraryItems(remote.defaults[path]);
      const edited = Object.hasOwn(defaults, path);
      const base = edited ? here : there;
      const extra = (edited ? there : here).filter(({ id }) => !known.has(id) && !base.some(item => item.id === id));
      if (extra.length) {
        defaults[path] = [...base, ...extra];
        if (edited) this.archive.changes[path] = defaults[path];
      }
    }
    const book = remote?.book === null ? { ...this.book.values, ...this.book.changes } : this.book.changes;
    return {
      defaults: Object.keys(defaults).length ? { ...defaults } : null,
      book: Object.keys(book).length ? { ...book } : null
    };
  }

  receive(remote: CloudPreferences, sent: CloudPreferences) {
    const firstBook = !this.hasBook;
    const local = this.archive.changes;
    acknowledge(local, sent.defaults);
    acknowledge(this.book.changes, sent.book);
    if (remote.defaults) {
      const base = fields(resetReaderPreferences(this.defaults));
      this.defaults = apply(this.defaults, base, mergeChanges(remote.defaults, local));
      for (const path of library) this.archive.libraryIds[path] = libraryItems(remote.defaults[path]).map(item => item.id);
    }
    if (remote.book) this.book.values = mergeChanges(remote.book, this.book.changes);
    if (firstBook && this.hasBook && this.scope === 'global') this.scope = 'book';
    if (!firstBook && !this.hasBook && this.scope === 'book') this.scope = 'global';
  }

  references(id: string): boolean {
    const path = 'epub.personal.paperImage';
    return this.assets().includes(id) || this.temporary[path] === id
      || Object.values(this.archive.books).some((book) => book.values[path] === id)
      || Object.values(this.archive.screens).some((screen) => screen.values[path] === id);
  }

  assets() {
    const { fonts, themes, paperImage } = this.defaults.epub.personal;
    const ids = new Set([...fonts.map((font) => font.id), ...themes.map((theme) => theme.backgroundId), paperImage]);
    const bookImage = this.book.values['epub.personal.paperImage'];
    if (typeof bookImage === 'string') ids.add(bookImage);
    return [...ids].filter((id): id is string => !!id && /^[a-zA-Z0-9_-]+$/.test(id));
  }
}
