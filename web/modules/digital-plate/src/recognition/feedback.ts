/** Feedback is limited to words entered in the feedback form. */
export type FeedbackDraft = { id: string; message: string }
export type FeedbackSender = (draft: FeedbackDraft, options: { signal: AbortSignal }) => Promise<unknown>

export const FEEDBACK_MAX_LENGTH = 2_000
export const FEEDBACK_KEY = 'tarelka:feedback:v1'

export function feedbackSent(answer: unknown, id: string): boolean {
  return typeof answer === 'object' && answer !== null &&
    'id' in answer && answer.id === id && 'status' in answer && answer.status === 'sent'
}

export const sendLocalFeedback: FeedbackSender = async (draft, { signal }) => {
  const response = await fetch('/__tarelka/feedback', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(draft),
    signal,
    redirect: 'error',
  })
  if (!response.ok) throw new Error('Feedback was not accepted')
  return response.json()
}
