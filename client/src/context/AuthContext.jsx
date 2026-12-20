/* eslint-disable react-refresh/only-export-components */
import { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { Amplify } from 'aws-amplify';
import { fetchAuthSession, signIn, signOut, signUp, confirmSignUp } from 'aws-amplify/auth';
import { cognitoUserPoolsTokenProvider } from 'aws-amplify/auth/cognito';
import { defaultStorage } from 'aws-amplify/utils';
import { decodeJwt } from '../utils/jwt';
import { getLocalMember, localMemberFor, localTestEnabled, setLocalMember } from '../localTestSession.js';

const userPoolId = import.meta.env.VITE_COGNITO_USER_POOL_ID;
const userPoolClientId = import.meta.env.VITE_COGNITO_USER_POOL_CLIENT_ID;

if (userPoolId && userPoolClientId) {
  Amplify.configure({
    Auth: {
      Cognito: {
        userPoolId,
        userPoolClientId,
        loginWith: { email: true },
      },
    },
  });
  cognitoUserPoolsTokenProvider.setKeyValueStorage(defaultStorage);
}

const AuthContext = createContext(null);

export function AuthProvider({ children }) {
  const [loading, setLoading] = useState(true);
  const [member, setMember] = useState(null);
  const [token, setToken] = useState(null);

  const restoreSession = useCallback(async () => {
    if (localTestEnabled) {
      const local = getLocalMember();
      setMember(local);
      setLoading(false);
      return local ? { member: local, token: null } : null;
    }
    if (!userPoolId || !userPoolClientId) {
      setLoading(false);
      return null;
    }

    try {
      const session = await fetchAuthSession();
      const accessToken = session.tokens?.accessToken?.toString();
      const idToken = session.tokens?.idToken?.toString();

      if (!accessToken) {
        setMember(null);
        setToken(null);
        return null;
      }

      const idPayload = idToken ? decodeJwt(idToken) : {};
      const accessPayload = decodeJwt(accessToken) ?? {};
      const groups = accessPayload?.['cognito:groups'] || idPayload?.['cognito:groups'] || [];
      const resolvedMember = {
        id: accessPayload.sub || idPayload?.sub || accessPayload.username,
        name: idPayload?.name || idPayload?.email || accessPayload.username || 'Member',
        email: idPayload?.email,
        shelterId: idPayload?.['custom:shelterId'] || undefined,
        role: groups[0] || idPayload?.['custom:role'] || 'DONOR',
        groups,
      };
      setToken(accessToken);
      setMember(resolvedMember);
      return { member: resolvedMember, token: accessToken };
    } catch {
      setMember(null);
      setToken(null);
      return null;
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    let active = true;
    Promise.resolve().then(() => {
      if (active) return restoreSession();
      return null;
    });
    return () => {
      active = false;
    };
  }, [restoreSession]);

  const login = async (email, password) => {
    if (localTestEnabled) {
      const local = localMemberFor(email);
      if (!local || !password) throw new Error('Use donor@local, volunteer@local or manager@local with any password.');
      setLocalMember(local);
      setMember(local);
      return { member: local, token: null };
    }
    if (!userPoolId || !userPoolClientId) {
      throw new Error('Cognito is not configured. Add the Cognito environment variables.');
    }
    await signIn({ username: email, password });
    return restoreSession();
  };

  const register = async ({ email, password, name }) => {
    if (!userPoolId || !userPoolClientId) {
      throw new Error('Cognito is not configured. Add the Cognito environment variables.');
    }
    return signUp({
      username: email,
      password,
      options: {
        userAttributes: {
          email,
          ...(name ? { name } : {}),
        },
      },
    });
  };

  const confirmRegistration = async ({ email, code }) => {
    if (!userPoolId || !userPoolClientId) {
      throw new Error('Cognito is not configured. Add the Cognito environment variables.');
    }
    return confirmSignUp({ username: email, confirmationCode: code });
  };

  const logout = async () => {
    if (localTestEnabled) {
      setLocalMember(null);
      setMember(null);
      return;
    }
    await signOut();
    setMember(null);
    setToken(null);
  };

  return (
    <AuthContext.Provider value={{ member, token, loading, login, register, confirmRegistration, logout }}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth must be used inside AuthProvider');
  return context;
}
