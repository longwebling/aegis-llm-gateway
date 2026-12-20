import Prism from 'prismjs'

// 显式挂到 globalThis，确保后续导入的 prism-clike / prism-java / prism-lua 能够安全注册语法
;(globalThis as unknown as { Prism: typeof Prism }).Prism = Prism

export { Prism }
