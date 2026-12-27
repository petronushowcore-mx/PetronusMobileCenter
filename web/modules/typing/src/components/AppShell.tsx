import { useEffect, useState } from 'react'
import { BarChart3, Gamepad2, Home, Keyboard, Medal, Settings } from 'lucide-react'
import { NavLink, Outlet } from 'react-router'
import { Logo } from '@/components/Logo'
import { getDesktopInfo } from '@/lib/storage'
import type { DesktopInfo } from '@/types'

const navigation = [
  { to: '/', label: 'Overview', icon: Home, end: true },
  { to: '/lessons', label: 'Lessons', icon: Keyboard },
  { to: '/arcade', label: 'Arcade', icon: Gamepad2 },
  { to: '/stats', label: 'Progress', icon: BarChart3 },
  { to: '/achievements', label: 'Achievements', icon: Medal },
]

export function AppShell() {
  const [info, setInfo] = useState<DesktopInfo | null>(null)
  useEffect(() => { getDesktopInfo().then(setInfo) }, [])
  return (
    <div className="app-shell">
      <aside className="sidebar">
        <Logo />
        <nav className="main-nav" aria-label="Main navigation">
          {navigation.map(({ to, label, icon: Icon, end }) => (
            <NavLink key={to} to={to} end={end} className={({ isActive }) => isActive ? 'active' : ''}>
              <Icon size={19} aria-hidden="true" /><span>{label}</span>
            </NavLink>
          ))}
        </nav>
        <div className="sidebar-bottom">
          <NavLink to="/settings" className={({ isActive }) => isActive ? 'active' : ''}><Settings size={19} /><span>Settings</span></NavLink>
          <div className="runtime-badge"><i className={info?.isDesktop ? 'online' : ''} /><span>{info?.isDesktop ? `Windows · ${info.arch}` : 'Local storage'}</span></div>
        </div>
      </aside>
      <main className="main-content"><Outlet /></main>
      <nav className="mobile-nav" aria-label="Mobile navigation">
        {navigation.slice(0, 4).map(({ to, label, icon: Icon, end }) => <NavLink key={to} to={to} end={end}><Icon size={20} /><span>{label}</span></NavLink>)}
      </nav>
    </div>
  )
}
