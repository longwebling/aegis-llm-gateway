import type { Config } from 'tailwindcss'
import animate from 'tailwindcss-animate'

export default {
  darkMode: 'class',
  content: ['./index.html', './src/**/*.{ts,tsx}'],
  theme: {
    extend: {
      colors: {
        bg: 'hsl(var(--bg) / <alpha-value>)',
        sidebar: 'hsl(var(--sidebar) / <alpha-value>)',
        panel: 'hsl(var(--panel) / <alpha-value>)',
        elevated: 'hsl(var(--elevated) / <alpha-value>)',
        line: {
          DEFAULT: 'hsl(var(--line) / <alpha-value>)',
          strong: 'hsl(var(--line-strong) / <alpha-value>)',
        },
        fg: 'hsl(var(--fg) / <alpha-value>)',
        muted: 'hsl(var(--muted) / <alpha-value>)',
        subtle: 'hsl(var(--subtle) / <alpha-value>)',
        accent: {
          DEFAULT: 'hsl(var(--accent) / <alpha-value>)',
          soft: 'hsl(var(--accent-soft) / <alpha-value>)',
        },
        ok: 'hsl(var(--ok) / <alpha-value>)',
        warn: 'hsl(var(--warn) / <alpha-value>)',
        bad: 'hsl(var(--bad) / <alpha-value>)',
        info: 'hsl(var(--info) / <alpha-value>)',
      },
      fontFamily: {
        display: ['"Manrope Variable"', '"PingFang SC"', '"HarmonyOS Sans SC"', '"Microsoft YaHei"', 'system-ui', 'sans-serif'],
        sans: ['"Inter Variable"', '"PingFang SC"', '"HarmonyOS Sans SC"', '"Microsoft YaHei"', 'system-ui', 'sans-serif'],
        showcase: ['"Google Sans Flex"', '"Inter Variable"', '"PingFang SC"', '"Microsoft YaHei"', 'system-ui', 'sans-serif'],
        mono: ['"JetBrains Mono Variable"', 'ui-monospace', 'SFMono-Regular', 'Menlo', 'Consolas', 'monospace'],
      },
      borderRadius: {
        lg: '8px',
        xl: '10px',
        '2xl': '16px',
      },
      keyframes: {
        'pulse-ring': { '0%': { transform: 'scale(.8)', opacity: '.8' }, '100%': { transform: 'scale(2.2)', opacity: '0' } },
        'slide-in': { from: { opacity: '0', transform: 'translateY(-4px)' }, to: { opacity: '1', transform: 'none' } },
        'showcase-in-next': {
          from: { opacity: '0.15', transform: 'translate3d(100%, 0, 0)' },
          to: { opacity: '1', transform: 'translate3d(0, 0, 0)' },
        },
        'showcase-out-next': {
          from: { opacity: '1', transform: 'translate3d(0, 0, 0)' },
          to: { opacity: '0', transform: 'translate3d(-100%, 0, 0)' },
        },
        'showcase-in-prev': {
          from: { opacity: '0.15', transform: 'translate3d(-100%, 0, 0)' },
          to: { opacity: '1', transform: 'translate3d(0, 0, 0)' },
        },
        'showcase-out-prev': {
          from: { opacity: '1', transform: 'translate3d(0, 0, 0)' },
          to: { opacity: '0', transform: 'translate3d(100%, 0, 0)' },
        },
      },
      animation: {
        'pulse-ring': 'pulse-ring 1.6s cubic-bezier(.2,.6,.4,1) infinite',
        'slide-in': 'slide-in .25s ease-out',
        'showcase-in-next': 'showcase-in-next 780ms cubic-bezier(0.22, 1, 0.36, 1) forwards',
        'showcase-out-next': 'showcase-out-next 780ms cubic-bezier(0.22, 1, 0.36, 1) forwards',
        'showcase-in-prev': 'showcase-in-prev 780ms cubic-bezier(0.22, 1, 0.36, 1) forwards',
        'showcase-out-prev': 'showcase-out-prev 780ms cubic-bezier(0.22, 1, 0.36, 1) forwards',
      },
    },
  },
  plugins: [animate],
} satisfies Config
