import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './production',
  timeout: 240_000,
  workers: 1,
  reporter: 'line',
  use: { baseURL: process.env.RESTOREJURY_TEST_URL ?? 'http://api:8080' },
})
