import http from 'k6/http';
import { check } from 'k6';

/**
 * Aegis LLM Gateway k6 压测脚本
 *
 * 使用示例：
 *   1. 直连 Mock LLM 基线压测：
 *      k6 run -e MODE=baseline benchmark/k6-gateway-load-test.js
 *   2. 过网关（关闭缓存）测网关自身额外开销：
 *      k6 run -e MODE=gateway_nocache benchmark/k6-gateway-load-test.js
 *   3. 过网关（开启语义缓存）测高频问答收益：
 *      k6 run -e MODE=gateway_cache benchmark/k6-gateway-load-test.js
 */
const MODE = __ENV.MODE || 'gateway_nocache';
const API_KEY = __ENV.API_KEY || 'sk-aegis-dev-123456';

export const options = {
    vus: Number(__ENV.VUS || 50),
    duration: __ENV.DURATION || '20s',
    thresholds: {
        http_req_failed: ['rate<0.01'],
    },
};

const HOT_PROMPTS = [
    'Java垃圾回收机制原理是什么？',
    'Redis持久化RDB和AOF的区别是什么？',
    'Spring WebFlux为什么适合AI网关场景？',
    'MySQL索引失效的常见场景有哪些？',
    'Kafka如何保证消息不丢失？'
];

export default function () {
    const isBaseline = MODE === 'baseline';
    const url = isBaseline
        ? 'http://localhost:8089/v1/chat/completions'
        : 'http://localhost:8080/v1/chat/completions';

    const headers = {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${API_KEY}`,
    };

    if (MODE === 'gateway_nocache') {
        headers['X-Aegis-No-Cache'] = 'true';
    }

    const prompt = MODE === 'gateway_cache'
        ? HOT_PROMPTS[Math.floor(Math.random() * HOT_PROMPTS.length)]
        : `压测唯一问题-${__VU}-${__ITER}`;

    const payload = JSON.stringify({
        model: isBaseline ? 'mock-gpt-4o-mini' : 'mock-chat',
        stream: false,
        temperature: 0.1,
        messages: [{ role: 'user', content: prompt }],
    });

    const res = http.post(url, payload, { headers });
    check(res, {
        'status is 200': (r) => r.status === 200,
    });
}
