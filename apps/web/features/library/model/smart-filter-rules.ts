import type { SmartFilterCondition, SmartFilterRules } from '../smart-filter-builder';

const VALUELESS_OPERATORS = new Set(['is_empty', 'is_not_empty', 'is_true', 'is_false']);

export function parseSmartFilterRules(value: string | null): SmartFilterRules {
  if (!value) return { combinator: 'ALL', conditions: [] };
  try {
    const parsed: unknown = JSON.parse(value);
    if (!parsed || typeof parsed !== 'object' || !('conditions' in parsed) || !Array.isArray(parsed.conditions)) {
      return { combinator: 'ALL', conditions: [] };
    }
    const conditions: SmartFilterCondition[] = [];
    const entries: unknown[] = parsed.conditions;
    for (const condition of entries) {
      if (!condition || typeof condition !== 'object' || !('field' in condition) || !('operator' in condition)
        || typeof condition.field !== 'string' || typeof condition.operator !== 'string') continue;
      const item = 'value' in condition ? condition.value : undefined;
      if (item !== undefined && typeof item !== 'string' && !(Array.isArray(item) && item.every((part) => typeof part === 'string'))) continue;
      conditions.push({ id: `route-filter-${conditions.length}`, field: condition.field, operator: condition.operator, value: item });
      if (conditions.length === 30) break;
    }
    return {
      combinator: 'combinator' in parsed && parsed.combinator === 'ANY' ? 'ANY' : 'ALL',
      conditions
    };
  } catch {
    return { combinator: 'ALL', conditions: [] };
  }
}

export function serializableSmartFilterRules(rules: SmartFilterRules) {
  return {
    combinator: rules.combinator,
    conditions: rules.conditions.map(({ field, operator, value }) => ({
      field,
      operator,
      ...(value === undefined ? {} : { value })
    }))
  };
}

export function smartFilterConditionComplete(condition: SmartFilterCondition) {
  if (VALUELESS_OPERATORS.has(condition.operator)) return true;
  if (condition.operator === 'between') {
    return Array.isArray(condition.value)
      && condition.value.length === 2
      && condition.value.every((item) => String(item).trim());
  }
  return !Array.isArray(condition.value) && Boolean(String(condition.value ?? '').trim());
}

export function applicableSmartFilterRules(rules: SmartFilterRules): SmartFilterRules {
  return {
    combinator: rules.combinator,
    conditions: rules.conditions.filter(smartFilterConditionComplete)
  };
}
