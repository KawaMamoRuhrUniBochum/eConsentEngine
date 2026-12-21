import { describe, expect, it } from 'vitest';
import { buildQuery, describeConsentStatus, fullName, germanDate, parseBirthDate } from './patients.js';

describe('patient search helpers', () => {
  it('reads German and ISO birth dates and refuses impossible ones', () => {
    expect(parseBirthDate('29.02.1980')).toBe('1980-02-29');
    expect(parseBirthDate('1.2.1999')).toBe('1999-02-01');
    expect(parseBirthDate('1980-02-29')).toBe('1980-02-29');
    expect(parseBirthDate('29.02.1981')).toBeNull();
    expect(parseBirthDate('31.04.2000')).toBeNull();
    expect(parseBirthDate('abc')).toBeNull();
    expect(parseBirthDate('')).toBeNull();
  });
  it('shows dates the German way', () => {
    expect(germanDate('1980-02-29')).toBe('29.02.1980');
    expect(germanDate(null)).toBe('');
  });
  it('builds the name for the session', () => {
    expect(fullName({ givenName: 'Anna', familyName: 'Müller' })).toBe('Anna Müller');
    expect(fullName({ familyName: 'Müller' })).toBe('Müller');
    expect(fullName(null)).toBe('');
  });
  it('the case number alone is enough, otherwise name and birth date are both needed', () => {
    expect(buildQuery({ caseNumber: ' V1 ', familyName: 'x' })).toEqual({ body: { caseNumber: 'V1' } });
    expect(buildQuery({ familyName: 'Müller', birthDate: '' }).problem).toMatch(/Fallnummer/);
    expect(buildQuery({ birthDate: '29.02.1980' }).problem).toMatch(/Fallnummer/);
    expect(buildQuery({ familyName: 'Müller', birthDate: '31.02.1980' }).problem).toMatch(/29.02.1980/);
    expect(buildQuery({ familyName: ' Müller ', givenName: ' ', birthDate: '29.02.1980' })).toEqual({ body: { familyName: 'Müller', birthDate: '1980-02-29' } });
    expect(buildQuery({ familyName: 'Müller', givenName: 'Anna', birthDate: '29.02.1980' }).body.givenName).toBe('Anna');
  });
});

describe('pre-check banner', () => {
  const base = { checked: true, target: 'gics', accepted: 2, declined: 1, withdrawn: 0 };
  it('nothing found: green light', () => {
    const b = describeConsentStatus({ ...base, state: 'NONE' });
    expect(b.tone).toBe('ok');
    expect(b.text).toMatch(/noch keine Einwilligung/);
    expect(b.text).toMatch(/in gICS/);
  });
  it('a valid consent warns with date and answers, but only as advice', () => {
    const b = describeConsentStatus({ ...base, state: 'VALID', signedAt: '2026-12-18T10:00:00Z' });
    expect(b.tone).toBe('warn');
    expect(b.text).toContain('18.12.2026');
    expect(b.text).toContain('2 zugestimmt, 1 abgelehnt');
    expect(b.text).not.toMatch(/widerrufen/);
    expect(describeConsentStatus({ ...base, state: 'VALID', signedAt: '2026-12-18T10:00:00Z', withdrawn: 1 }).text).toContain('1 widerrufen');
  });
  it('an invalid consent says a new one is possible', () => {
    const b = describeConsentStatus({ ...base, state: 'INVALID', signedAt: '2026-11-02T09:00:00Z' });
    expect(b.tone).toBe('ok');
    expect(b.text).toMatch(/nicht mehr gültig/);
    expect(b.text).toContain('02.11.2026');
  });
  it('a partial Widerruf is shown with the module list', () => {
    const b = describeConsentStatus({ ...base, state: 'PARTLY_WITHDRAWN', signedAt: '2026-12-18T10:00:00Z', accepted: 1, declined: 0, withdrawn: 1,
      modules: [{ name: 'PATDAT', state: 'ACCEPTED' }, { name: 'BIOMAT', state: 'WITHDRAWN' }] });
    expect(b.tone).toBe('warn');
    expect(b.text).toMatch(/teilweise widerrufen/);
    expect(b.modules.map((m) => m.label)).toEqual(['stimmt zu', 'widerrufen']);
  });
  it('a complete withdrawal and a consent of another form', () => {
    expect(describeConsentStatus({ ...base, state: 'WITHDRAWN' }).text).toMatch(/vollständig widerrufen/);
    expect(describeConsentStatus({ ...base, state: 'VALID', viaOtherForm: true }).text).toMatch(/anderes Formular/);
  });
  it('no answer shows the reason, nothing else', () => {
    expect(describeConsentStatus({ checked: false, message: 'Prüfung nicht möglich: x' })).toEqual({ tone: 'muted', text: 'Prüfung nicht möglich: x', modules: [] });
    expect(describeConsentStatus({ checked: false }).text).toBe('Prüfung nicht möglich.');
    expect(describeConsentStatus(null)).toBeNull();
  });
});
