import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Activity, Eraser, MonitorPlay, RotateCcw, Settings2 } from 'lucide-react'
import { useRef, useState } from 'react'
import { NavLink, useNavigate } from 'react-router-dom'
import { Button } from '@/components/ui/primitives'
import { Sheet } from '@/components/ui/sheet'
import { api } from '@/lib/api'
import { enterFullscreen } from '@/lib/fullscreen'
import { useLiveEvents } from '@/lib/live-events'
import { useOverview } from '@/lib/queries'

const links = [
  ['/', '总览'],
  ['/playground', 'Playground'],
  ['/channels', '通道与路由'],
  ['/audit', '调用审计'],
]
const actions = {
  cache: { label: '清空缓存', message: '已缓存的语义结果将被清除，后续请求需要重新计算。', run: api.clearCache },
  reset: { label: '重置统计', message: '将清除网关统计及最近调用列表，此操作无法撤销。', run: api.resetMetrics },
}

export function Topbar() {
  const navigate = useNavigate()
  const { status, clear } = useLiveEvents()
  const qc = useQueryClient()
  const [open, setOpen] = useState(false)
  const [action, setAction] = useState<keyof typeof actions>()
  const trigger = useRef<HTMLButtonElement>(null)
  const { data, isError } = useOverview()
  const mutation = useMutation({
    mutationFn: (key: keyof typeof actions) => actions[key].run(),
    onSuccess: (_, key) => {
      if (key === 'reset') {
        clear()
        qc.invalidateQueries()
      }
      setAction(undefined)
    },
  })
  const state = { live: '实时连接', connecting: '连接中', down: '连接断开' }[status]

  return (
    <header className="mast">
      <div className="shell">
        <NavLink to="/" className="brand">
          <img alt="" src={import.meta.env.BASE_URL + 'aegis.svg'} />
          Aegis
        </NavLink>
        <nav aria-label="控制台">
          {links.map(([path, name]) => (
            <NavLink key={path} to={path} end>
              {name}
            </NavLink>
          ))}
        </nav>
        <div className="flex items-center gap-2 ml-auto">
          <span className={'connection ' + status} role="status" title="SSE 事件流">
            <Activity size={16} />
            {state}
          </span>
          <Button
            variant="ghost"
            aria-label="演示模式"
            title="演示模式 (F)"
            onClick={() => {
              enterFullscreen()
              navigate('/showcase')
            }}
          >
            <MonitorPlay />
            <span className="hidden lg:inline">演示模式</span>
          </Button>
          <Button
            ref={trigger}
            variant="ghost"
            aria-label="网关管理"
            title="网关管理"
            onClick={() => {
              setOpen(true)
              setAction(undefined)
              mutation.reset()
            }}
          >
            <Settings2 />
          </Button>
        </div>
      </div>
      <Sheet
        title="网关管理"
        description="当前网关配置与维护操作"
        returnTo={trigger.current}
        open={open}
        onOpenChange={(v) => {
          if (!mutation.isPending) setOpen(v)
        }}
      >
        {data ? (
          <dl className="facts">
            <dt>API Key 鉴权</dt>
            <dd>{data.authEnabled ? '开启' : '关闭'}</dd>
            <dt>限流模式</dt>
            <dd>{data.rateLimitMode}</dd>
            <dt>语义缓存</dt>
            <dd>{data.semanticCacheEnabled ? '开启' : '关闭'}</dd>
            <dt>安全护栏</dt>
            <dd>{data.guardrailEnabled ? '开启' : '关闭'}</dd>
          </dl>
        ) : (
          <p>{isError ? '配置读取失败' : '正在读取配置…'}</p>
        )}
        <div className="mt-6 flex gap-3">
          <Button
            disabled={mutation.isPending}
            onClick={() => {
              mutation.reset()
              setAction('cache')
            }}
          >
            <Eraser />
            清空缓存
          </Button>
          <Button
            disabled={mutation.isPending}
            onClick={() => {
              mutation.reset()
              setAction('reset')
            }}
          >
            <RotateCcw />
            重置统计
          </Button>
        </div>
        {action && (
          <div className="mt-5 space-y-4">
            <p role="alert">{actions[action].message}</p>
            <Button disabled={mutation.isPending} variant="danger" onClick={() => mutation.mutate(action)}>
              {mutation.isPending ? '处理中…' : '确认' + actions[action].label}
            </Button>
            <Button
              disabled={mutation.isPending}
              variant="ghost"
              onClick={() => {
                setAction(undefined)
                mutation.reset()
              }}
            >
              取消
            </Button>
          </div>
        )}
        {mutation.isError && (
          <p role="alert" className="mt-4 text-bad">
            操作失败，请检查网关连接后重试。
          </p>
        )}
        {mutation.isSuccess && (
          <p role="status" className="mt-4 text-ok">
            {actions[mutation.variables].label}完成
          </p>
        )}
      </Sheet>
    </header>
  )
}
