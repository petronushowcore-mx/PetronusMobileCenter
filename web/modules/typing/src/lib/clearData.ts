export async function clearStoredData(): Promise<void> {
  if (window.klavish) await window.klavish.clearData()
  else localStorage.removeItem('klavish-state-v1')
}
