import { Shell, useTitle } from '../../app/Shell'
import { useAccount } from '../../services/live/api'

/** Kept in step with "Privacy and retention" in docs/security-model.md. */
export function PrivacyPage() {
  const account = useAccount()
  useTitle('What we keep')
  return (
    <Shell narrow>
      <div className="stack">
        <h1>What LiveLight keeps</h1>
        <h2>If you play</h2>
        <p>The name you type, your team, when you buzzed and how it was judged. No email, phone number or account. A cookie lets this browser back into the room for a week.</p>
        <h2>If you organise</h2>
        <p>With an account: your email, your name and a scrambled form of your password. Your events and their results are there for you to download or delete.</p>
        <h2>For how long</h2>
        <ul>
          <li>Events without an account: {account?.guestRetentionDays ?? 30} days after the last change. Saved events: {account?.ownerRetentionDays ?? 180} days. Existing events keep the period they started with.</li>
          <li>Deleting an event deletes its players, answers and scores straight away.</li>
          <li>A record of administrator and security actions: one year. It has names and room codes, and no passwords.</li>
          <li>Backups made by whoever runs this site may keep deleted data a little longer.</li>
        </ul>
        <p>There is no advertising or tracking. This is a test site: please use made-up data.</p>
      </div>
    </Shell>
  )
}
