import { createContext, useContext } from 'react';

export const AuthContext = createContext(null);

/** {user, logout, refresh} of the signed-in person. Outside the gate (tests) it is null. */
export const useAuth = () => useContext(AuthContext);

/** True when the person has the role. Without a gate (tests) everything is shown. */
export function useCan(...roles) {
  const a = useAuth();
  return !a || roles.some((r) => a.user.roles.includes(r));
}
