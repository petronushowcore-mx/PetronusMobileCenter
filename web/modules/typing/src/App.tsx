import { Navigate, Route, Routes, useParams } from 'react-router'
import { AppShell } from '@/components/AppShell'
import Home from '@/pages/Home'
import Lessons from '@/pages/Lessons'
import Practice from '@/pages/Practice'
import Arcade from '@/pages/Arcade'
import Stats from '@/pages/Stats'
import Achievements from '@/pages/Achievements'
import Settings from '@/pages/Settings'
import OrbitGame from '@/game/OrbitGame'
import SprintGame from '@/game/SprintGame'

function PracticeRoute() {
  const { lessonId } = useParams()
  return <Practice key={lessonId} />
}

export default function App() {
  return (
    <Routes>
      <Route element={<AppShell />}>
        <Route path="/" element={<Home />} />
        <Route path="/lessons" element={<Lessons />} />
        <Route path="/arcade" element={<Arcade />} />
        <Route path="/stats" element={<Stats />} />
        <Route path="/achievements" element={<Achievements />} />
        <Route path="/settings" element={<Settings />} />
      </Route>
      <Route path="/practice/:lessonId" element={<PracticeRoute />} />
      <Route path="/arcade/orbit" element={<OrbitGame />} />
      <Route path="/arcade/sprint" element={<SprintGame />} />
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  )
}
