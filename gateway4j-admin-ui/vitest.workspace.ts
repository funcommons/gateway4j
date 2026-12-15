import { defineWorkspace } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

const alias = {
  '@': resolve(__dirname, 'src')
}

export default defineWorkspace([
  {
    plugins: [vue()],
    resolve: { alias },
    test: {
      name: 'app',
      environment: 'jsdom',
      globals: true,
      include: ['src/**/*.test.ts'],
      setupFiles: ['src/test-utils/app-setup.ts'],
      exclude: [
        'src/components/sdk/**',
        'e2e/**',
        'node_modules/**'
      ]
    }
  },
  {
    plugins: [vue()],
    resolve: { alias },
    test: {
      name: 'sdk',
      environment: 'jsdom',
      globals: true,
      include: ['src/components/sdk/**/*.test.ts'],
      setupFiles: ['src/components/sdk/__tests__/setup.ts'],
      server: {
        deps: {
          inline: ['element-plus']
        }
      }
    }
  }
])
