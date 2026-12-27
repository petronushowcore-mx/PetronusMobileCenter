import { useRef, useState } from 'react'
import { useI18n } from '@/i18n/context'
import { withDeadline } from '@/recognition/deadline'
import { FEEDBACK_KEY, FEEDBACK_MAX_LENGTH, feedbackSent, sendLocalFeedback, type FeedbackDraft, type FeedbackSender } from '@/recognition/feedback'
import Modal from './Modal'

function loadDraft(): FeedbackDraft | null {
  try {
    const raw = localStorage.getItem(FEEDBACK_KEY)
    const value: unknown = raw ? JSON.parse(raw) : null
    if (!value || typeof value !== 'object' || !('id' in value) || !('message' in value)) return null
    const { id, message } = value
    if (typeof id !== 'string' || !/^[a-f0-9-]{36}$/.test(id) || typeof message !== 'string' || message.length > FEEDBACK_MAX_LENGTH) return null
    return { id, message }
  } catch {
    return null
  }
}

function storeDraft(draft: FeedbackDraft | null): boolean {
  try {
    if (draft) localStorage.setItem(FEEDBACK_KEY, JSON.stringify(draft))
    else localStorage.removeItem(FEEDBACK_KEY)
    return true
  } catch {
    return false
  }
}

type Status = 'idle' | 'sending' | 'sent' | 'failed' | 'saved' | 'saveFailed'

export default function FeedbackControl({ send }: { send?: FeedbackSender }) {
  const { t } = useI18n()
  const [draft, setDraft] = useState(loadDraft)
  const [text, setText] = useState(draft?.message ?? '')
  const [open, setOpen] = useState(false)
  const [status, setStatus] = useState<Status>('idle')
  const [receipt, setReceipt] = useState('')
  const pending = useRef(false)
  const local = send === sendLocalFeedback

  const submit = async () => {
    if (pending.current) return
    const message = text.trim()
    if (!message || message.length > FEEDBACK_MAX_LENGTH) return
    const current = draft?.message === message ? draft : { id: crypto.randomUUID(), message }
    setDraft(current)
    const saved = storeDraft(current)
    if (!send) {
      setStatus(saved ? 'saved' : 'saveFailed')
      return
    }
    pending.current = true
    setStatus('sending')
    try {
      const answer = await withDeadline((signal) => send(current, { signal }), {
        timeoutMs: 12_000,
        onTimeout: () => new Error('Feedback receipt timed out'),
      })
      if (!feedbackSent(answer, current.id)) throw new Error('Invalid feedback receipt')
      if (loadDraft()?.id === current.id) storeDraft(null)
      setDraft(null)
      setText('')
      setReceipt(current.id)
      setStatus('sent')
    } catch {
      setStatus('failed')
    } finally {
      pending.current = false
    }
  }

  return <>
    <button type="button" className="feedback-button" onClick={() => setOpen(true)} data-testid="feedback-open">{t('feedback.open')}</button>
    {open && <Modal title={t('feedback.title')} onClose={() => { if (!pending.current) setOpen(false) }}>
      <form className="feedback-form" onSubmit={(event) => { event.preventDefault(); void submit() }}>
        <label className="field-group"><span>{t('feedback.message')}</span>
          <textarea className="text-input" rows={4} value={text} disabled={status === 'sending'} maxLength={FEEDBACK_MAX_LENGTH} onChange={(event) => { setText(event.target.value); setStatus('idle') }} data-testid="feedback-text" data-autofocus />
        </label>
        {!send && <p>{t('feedback.local')}</p>}
        {local && <p>{t('feedback.inbox')}</p>}
        {status !== 'idle' && <p role={status === 'failed' || status === 'saveFailed' ? 'alert' : 'status'} data-testid="feedback-status">{t(local && status === 'sent' ? 'feedback.sentLocal' : `feedback.${status}`, { id: receipt })}</p>}
        <button type="submit" className="button button-primary" disabled={!text.trim() || status === 'sending'} data-testid="feedback-submit">{t(send ? 'feedback.send' : 'feedback.save')}</button>
      </form>
    </Modal>}
  </>
}
