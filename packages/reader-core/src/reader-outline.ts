export type ReaderOutlineEntry = Readonly<{
  id: string;
  title: string;
  depth: number;
  navigable: boolean;
}>;

const numeral = '[0-9零〇一二两兩三四五六七八九十百千万萬亿億]+';
const queryNumber = new RegExp('^(?:第|chapter|ch\\.?)?(' + numeral + ')[章回节節话話篇]?$');
const titleNumber = new RegExp('(?:第|^chapter|^ch\\.?)(' + numeral + ')|^(' + numeral + ')(?:[章回节節话話篇]|$|[.、：:—_-])|^([0-9]+)');
const units = new Map(Object.entries({ 十: 10, 百: 100, 千: 1000, 万: 10000, 萬: 10000, 亿: 100000000, 億: 100000000 }));

function compact(text: string) {
  return text.toLowerCase().replace(/\s+/gu, '').replace(/[０-９]/gu, (value) => String(value.charCodeAt(0) - 0xff10));
}

function ordinal(token?: string) {
  if (!token) return null;
  let total = 0;
  let section = 0;
  let digits = 0;
  for (const char of token) {
    const unit = units.get(char);
    if (!unit) {
      const digit = '零一二三四五六七八九'.indexOf(char);
      digits = digits * 10 + (digit >= 0 ? digit : char === '〇' ? 0 : char === '两' || char === '兩' ? 2 : Number(char));
    } else {
      if (unit >= 10000) {
        total += (section + digits || 1) * unit;
        section = 0;
      } else section += (digits || 1) * unit;
      digits = 0;
    }
  }
  const result = total + section + digits;
  return Number.isSafeInteger(result) ? result : null;
}

/** Index once per authored outline. Queries return original row indices, never new navigation identities. */
export class ReaderOutline {
  readonly branches = new Set<string>();
  private readonly parent: number[] = [];
  private readonly titles: string[] = [];
  private readonly numbered = new Map<number, number[]>();
  private readonly targets: number[] = [];

  constructor(readonly entries: readonly ReaderOutlineEntry[]) {
    const stack: number[] = [];
    entries.forEach((entry, index) => {
      while (stack.length && entries[stack[stack.length - 1]!]!.depth >= entry.depth) stack.pop();
      const parent = stack[stack.length - 1] ?? -1;
      this.parent.push(parent);
      if (parent >= 0) this.branches.add(entries[parent]!.id);
      stack.push(index);
      const title = compact(entry.title);
      this.titles.push(title);
      if (!entry.navigable) return;
      this.targets.push(index);
      const match = titleNumber.exec(title);
      const number = ordinal(match?.[1] ?? match?.[2] ?? match?.[3]);
      if (number !== null) {
        const found = this.numbered.get(number) ?? [];
        found.push(index);
        this.numbered.set(number, found);
      }
    });
  }

  ancestors(index: number) {
    const result: string[] = [];
    for (let i = this.parent[index] ?? -1; i >= 0; i = this.parent[i] ?? -1) result.push(this.entries[i]!.id);
    return result.reverse();
  }

  visible(query: string, folded: ReadonlySet<string>) {
    const key = compact(query);
    const number = ordinal(queryNumber.exec(key)?.[1]);
    if (number !== null) {
      const matches = this.numbered.get(number);
      if (matches) return matches;
      const target = this.targets[number - 1];
      if (target !== undefined) return [target];
    }
    const result: number[] = [];
    let hiddenAfter: number | null = null;
    this.entries.forEach((entry, index) => {
      if (key) {
        if (this.titles[index]?.includes(key)) result.push(index);
      } else {
        if (hiddenAfter !== null && entry.depth > hiddenAfter) return;
        result.push(index);
        hiddenAfter = folded.has(entry.id) ? entry.depth : null;
      }
    });
    return result;
  }
}
