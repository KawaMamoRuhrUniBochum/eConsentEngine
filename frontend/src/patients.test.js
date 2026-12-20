import { describe, expect, it } from 'vitest';
import { buildQuery, fullName, germanDate, parseBirthDate } from './patients.js';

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
