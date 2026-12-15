import tseslint from 'typescript-eslint'
import pluginVue from 'eslint-plugin-vue'
import vueI18n from '@intlify/eslint-plugin-vue-i18n'
import globals from 'globals'
import fc from './src/components/sdk/eslint/index.js'

export default tseslint.config(
  {
    ignores: [
      'dist/**',
      'node_modules/**',
      'src/components/sdk/**',
      'test-results/**',
      'playwright-report/**',
      'coverage/**',
      '**/*.d.ts',
      '.probe-tmp.mjs',
      'dbg-*.mjs',
    ],
  },

  ...tseslint.configs.recommended,
  ...pluginVue.configs['flat/essential'],

  {
    files: ['**/*.vue'],
    languageOptions: {
      parserOptions: {
        parser: tseslint.parser,
        ecmaVersion: 'latest',
        sourceType: 'module',
        extraFileExtensions: ['.vue'],
      },
    },
  },

  // fc-web-sdk v2.0.0 官方 ESLint 规则（宿主只装配，不复制规则源码）
  {
    files: ['src/**/*.vue'],
    plugins: { fc },
    rules: {
      'vue/no-restricted-syntax': ['error', ...fc.restrictedSyntax],
      'fc/require-fc-class': 'error',
      'fc/prefer-fc-button': 'warn',
    },
  },

  {
    files: ['**/*.vue'],
    plugins: { '@intlify/vue-i18n': vueI18n },
    rules: {
      '@intlify/vue-i18n/no-raw-text': 'warn',
    },
  },

  {
    files: ['src/**/*.{ts,vue}'],
    languageOptions: { globals: { ...globals.browser } },
  },
  {
    files: ['*.config.ts', '*.config.js', 'e2e/**/*.ts', 'e2e-gateway/**/*.ts', 'e2e-regression/**/*.ts'],
    languageOptions: { globals: { ...globals.node } },
  },

  {
    rules: {
      '@typescript-eslint/no-explicit-any': 'off',
      '@typescript-eslint/no-unused-vars': [
        'warn',
        { argsIgnorePattern: '^_', varsIgnorePattern: '^_', caughtErrorsIgnorePattern: '^_' },
      ],
      'vue/multi-word-component-names': 'off',
    },
  },

  {
    files: ['**/*.cjs'],
    languageOptions: { globals: { ...globals.node } },
    rules: {
      '@typescript-eslint/no-require-imports': 'off',
    },
  },

  {
    linterOptions: { reportUnusedDisableDirectives: 'off' },
  },
)
