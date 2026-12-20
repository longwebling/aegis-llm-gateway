import { Prism } from './prism-core'
import 'prismjs/components/prism-clike'
import 'prismjs/components/prism-java'
import 'prismjs/components/prism-lua'
import type { PrismTheme } from 'prism-react-renderer'

export { Prism }

/**
 * 面向 DeepMind #121317 深炭底的低饱和度编辑风代码高亮配色：
 * 保持克制可读，不出现刺眼霓虹色。
 */
export const SHOWCASE_CODE_THEME: PrismTheme = {
  plain: {
    color: '#d4dae3',
    backgroundColor: 'transparent',
  },
  styles: [
    { types: ['comment', 'prolog', 'doctype', 'cdata'], style: { color: '#6b7380', fontStyle: 'italic' } },
    { types: ['punctuation', 'operator'], style: { color: '#8f98a6' } },
    { types: ['keyword', 'atrule', 'important'], style: { color: '#a8b7fa' } },
    { types: ['class-name', 'builtin', 'namespace', 'annotation'], style: { color: '#9ad1d4' } },
    { types: ['function', 'method'], style: { color: '#e2e8f0' } },
    { types: ['string', 'char', 'attr-value', 'regex'], style: { color: '#9ec6a8' } },
    { types: ['number', 'boolean', 'constant', 'symbol'], style: { color: '#dfc092' } },
    { types: ['variable', 'property'], style: { color: '#cbd5e1' } },
  ],
}
