import { renderToStaticMarkup } from 'react-dom/server'
import { expect, test } from 'vitest'
import { App } from './App'

test('identifies the project and its current status', () => {
  const page = renderToStaticMarkup(<App />)
  expect(page).toContain('<h1>RestoreJury</h1>')
  expect(page).toContain('under development')
})
