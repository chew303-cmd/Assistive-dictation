import { useEffect, useState } from 'react';

const tokenKey = 'mindlink.token';

export const auth = {
  get: () => sessionStorage.getItem(tokenKey),
  set: (token: string) => sessionStorage.setItem(tokenKey, token),
  clear: () => sessionStorage.removeItem(tokenKey),
};

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

export async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const headers = new Headers(options.headers);
  const token = auth.get();
  if (token && !path.startsWith('/auth/')) headers.set('Authorization', `Bearer ${token}`);
  if (options.body) headers.set('Content-Type', 'application/json');
  const response = await fetch(path, { ...options, headers });
  const result = await response.json().catch(() => null);
  if (!response.ok || result?.code !== 200) {
    const status = result?.code ?? response.status;
    if (status === 401 && path !== '/auth/login') {
      auth.clear();
      const next = window.location.pathname + window.location.search;
      window.location.replace(`/login?next=${encodeURIComponent(next)}`);
    }
    throw new ApiError(status, result?.message || '暂时无法连接，请重试。');
  }
  return result.data as T;
}

export async function upload<T>(path: string, body: FormData): Promise<T> {
  const headers = new Headers();
  const token = auth.get();
  if (token) headers.set('Authorization', `Bearer ${token}`);
  const response = await fetch(path, { method: 'POST', body, headers });
  const result = await response.json().catch(() => null);
  if (!response.ok || result?.code !== 200) {
    throw new ApiError(result?.code ?? response.status, result?.message || '暂时无法连接，请重试。');
  }
  return result.data as T;
}

export function post<T>(path: string, body?: object) {
  return request<T>(path, { method: 'POST', body: body ? JSON.stringify(body) : undefined });
}

export function put<T>(path: string, body?: object) {
  return request<T>(path, { method: 'PUT', body: body ? JSON.stringify(body) : undefined });
}

export function remove<T>(path: string) {
  return request<T>(path, { method: 'DELETE' });
}

export function errorText(error: unknown) {
  return error instanceof ApiError ? error.message : '暂时无法连接，请重试。';
}

type Resource<T> = { path: string; data?: T; error?: string };

export function useResource<T>(path: string | null) {
  const [state, setState] = useState<Resource<T>>();
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    request<T>(path, { signal: controller.signal })
      .then(data => setState({ path, data }))
      .catch(error => {
        if (!controller.signal.aborted) setState({ path, error: errorText(error) });
      });
    return () => controller.abort();
  }, [path, retry]);
  const current = state?.path === path ? state : undefined;
  return {
    data: current?.data,
    error: current?.error,
    loading: path !== null && !current,
    reload: () => { setState(undefined); setRetry(value => value + 1); },
  };
}

export type User = { username: string; nickname: string };
export type Unit = { id: string; name: string; description: string; wordCount: number };
export type Word = { id: string; spelling: string; meaning: string; example: string };
export type CurrentItem = { itemId: string; position: number; prompt: string };
export type ItemResult = CurrentItem & {
  submittedAnswer: string;
  expectedSpelling: string;
  correct: boolean;
  elapsedMs: number;
  suggestion: string | null;
  asrText?: string | null;
  source?: string;
  repeatCount?: number;
  pauseMs?: number | null;
  responseMs?: number | null;
  errorCause?: ErrorCause | null;
  errorCauseLabel?: string | null;
  errorRule?: string | null;
  nearMiss?: number | null;
};
export type CatalogWord = {
  id: number;
  unitId: number;
  unitName: string;
  spelling: string;
  meaning: string;
  prompt: string;
  knowledgeCode: string;
  knowledgeName: string;
  enabled: boolean;
  sortOrder: number;
};
export type KnowledgePoint = {
  code: string;
  name: string;
  description: string;
  errorNotes: string;
  enabled: boolean;
  wordCount: number;
  words: string[];
};
export type Attempt = {
  itemId: string;
  sessionId: string;
  unitName: string;
  spelling: string;
  answer: string;
  correct: boolean;
  elapsedMs: number | null;
  responseMs: number | null;
  repeatCount: number;
  pauseMs: number | null;
  asrText: string | null;
  source: string;
  knowledgeCode: string;
  knowledgeName: string;
  answeredAt: string;
  errorCause: ErrorCause | null;
  errorCauseLabel: string | null;
  hint: string | null;
  rule: string | null;
  nearMiss: number;
  remedial?: boolean;
};
export type RemedialSuggestion = {
  itemId: string;
  cause: ErrorCause;
  causeLabel: string;
  knowledgeCode: string;
  knowledgeName: string;
  spelling: string;
  answer: string;
  hint: string | null;
  strategy: string;
  strategyLabel: string;
  practiceWord: string;
  practiceMeaning: string;
  prompt: string;
};
export type Remediation = {
  suggestions: RemedialSuggestion[];
  note: string;
};
export type ProcessEvent = {
  id: string;
  sessionKey: string;
  eventType: string;
  occurredAt: string | null;
  source: string;
  payload: string;
};
export type ErrorCause = 'CANNOT_READ' | 'UNSTABLE' | 'CONFUSED';
export type CauseCount = { code: ErrorCause; label: string; count: number };
export type MistakeReport = {
  itemId: string;
  spelling: string;
  answer: string;
  errorCause: ErrorCause;
  errorCauseLabel: string;
  hint: string | null;
  rule: string;
  nearMiss: number;
  repeatCount: number;
  pauseMs: number | null;
  responseMs: number | null;
};
export type ConceptReport = {
  code: string;
  name: string;
  answered: number;
  correct: number;
  accuracy: number;
  avgElapsedMs: number | null;
  avgRepeats: number;
  wrongWords: string[];
  causes: CauseCount[];
  mistakes: MistakeReport[];
};
export type LearningReport = {
  answered: number;
  correct: number;
  accuracy: number;
  avgElapsedMs: number | null;
  totalRepeats: number;
  causes: CauseCount[];
  concepts: ConceptReport[];
};
export type ErrorModelClass = { code: ErrorCause; label: string; count: number };
export type ErrorModelKnowledge = { code: string; label: string; count: number };
export type ErrorModelMetric = {
  code: ErrorCause;
  label: string;
  precision: number;
  recall: number;
  f1: number;
  support: number;
};
export type ErrorModelShap = {
  name: string;
  label: string;
  meanAbsShap: number;
  byClass: Partial<Record<ErrorCause, number>>;
};
export type ErrorModelReport = {
  available: boolean;
  dataSource: 'synthetic' | 'real' | null;
  dataSourceLabel: string | null;
  sampleCount: number;
  realSampleCount: number;
  trainCount: number | null;
  testCount: number | null;
  trainedAt: string | null;
  model: string | null;
  explainer: string | null;
  labelSource: string | null;
  disclaimer: string;
  note: string | null;
  classes: ErrorModelClass[];
  knowledge: ErrorModelKnowledge[];
  metrics: {
    accuracy: number;
    macroF1: number;
    trainAccuracy: number;
    majorityBaseline: number;
    perClass: ErrorModelMetric[];
  } | null;
  shap: ErrorModelShap[];
};
export type DeviceBinding = {
  bound: boolean;
  deviceId: string | null;
  boundAt: string | null;
};
export type DeviceActivity = {
  lastDeviceAnswerAt: string | null;
  deviceAnswersToday: number;
  lastEventAt: string | null;
  note: string;
};
export type Summary = {
  sessionId: string;
  unitName: string;
  status: 'IN_PROGRESS' | 'COMPLETED';
  createdAt: string;
  completedAt: string | null;
  sourceSessionId: string | null;
  totalItems: number;
  correctCount: number;
  answeredCount: number;
};
export type Session = Omit<Summary, 'answeredCount'> & {
  currentItem: CurrentItem | null;
  answeredItems: ItemResult[];
  transferAvailable: boolean;
  transferSessionId: string | null;
};
export type SessionPage = { sessions: Summary[]; total: number; page: number; pageSize: number };
export type Overview = {
  sessionCount: number;
  answeredCount: number;
  correctCount: number;
  activeSession: Summary | null;
  recentSessions: Summary[];
};

export type TextbookWord = { id: number; word: string; meaning: string; verified: boolean };
export type TextbookLesson = {
  id: number; code: string; title: string; verified: boolean; sourceNote: string; wordCount: number;
};
export type TextbookVolume = {
  id: number; grade: number; term: string; title: string; verified: boolean; lessons: TextbookLesson[];
};
export type TextbookEdition = { id: number; code: string; name: string; volumes: TextbookVolume[] };
export type TextbookSubject = { id: number; code: string; name: string; editions: TextbookEdition[] };
export type TextbookLessonDetail = {
  id: number; subjectCode: string; subjectName: string; editionName: string; grade: number; term: string;
  volumeTitle: string; volumeVerified: boolean; code: string; title: string; verified: boolean;
  sourceNote: string; textbookLabel: string; words: TextbookWord[];
};
export type LessonWordProgress = { index: number; word: string; meaning: string; played: boolean; current: boolean };
export type LessonTask = {
  taskId: string; sessionId: string; lessonId: string | null; subjectCode: string; mode: 'READ_ONLY' | 'VOICE';
  status: string; currentIndex: number; playedCount: number; wordCount: number; textbookLabel: string;
  command: string; listensForAnswer: boolean; gradingStatus: string; words: LessonWordProgress[];
};
export type LessonTaskSummary = {
  taskId: string; sessionId: string; textbookLabel: string; mode: string; status: string;
  playedCount: number; wordCount: number; gradingStatus: string; createdAt: string;
};

export type ParentDay = { date: string; answered: number; correct: number; accuracy: number };
export type ParentSubject = {
  code: string; name: string; sessionCount: number; answered: number; correct: number; accuracy: number | null;
};
export type ParentLesson = {
  lessonId: string | null; subjectCode: string; subjectName: string; title: string; label: string;
  answered: number; correct: number; accuracy: number | null;
};
export type ParentGrade = {
  taskId: string; lessonId: string; subjectCode: string; subjectName: string; title: string; label: string;
  score: number; comment: string; gradedAt: string | null; correct: number; total: number;
};
export type ParentWord = {
  spelling: string; writing: string; wrongCount: number; attemptCount: number; lastWrong: boolean;
  source: string; lessonId: string | null; lessonTitle: string; lessonLabel: string;
  subjectCode: string; subjectName: string;
};
export type LessonAction = {
  lessonId: string; title: string; label: string; subjectCode: string; mode: string; words: string[];
};
export type ParentReport = {
  range: string; rangeLabel: string; fromDate: string; toDate: string; empty: boolean;
  sessionCount: number; remedialCount: number; answered: number; correct: number; accuracy: number;
  summary: string; daily: ParentDay[]; subjects: ParentSubject[]; lessons: ParentLesson[];
  gradingHistory: ParentGrade[]; causes: CauseCount[]; unmastered: ParentWord[]; lessonActions: LessonAction[];
};

export const practicePath = (id: string) => `/app/practice?sessionId=${id}`;
export const sessionEndpoint = (id: string) => `/api/practice/sessions/${encodeURIComponent(id)}`;
export const accuracy = (correct: number, total: number) => total ? `${(100 * correct / total).toFixed(1)}%` : '—';
export const dateLabel = (value: string) => new Date(value).toLocaleString('zh-CN', {
  month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit',
});
