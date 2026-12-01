import { fileURLToPath, URL } from 'node:url';

import tailwindcss from '@tailwindcss/vite';
import vue from '@vitejs/plugin-vue';
import { defineConfig, loadEnv } from 'vite';

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const base = env.VITE_BASE || '/';
  const apiTarget = env.VITE_PROXY_TARGET || 'http://127.0.0.1:48080';

  return {
    base,
    plugins: [vue(), tailwindcss()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      host: true,
      port: 5175,
      proxy: {
        '/admin-api': {
          target: apiTarget,
          changeOrigin: true,
        },
        '/system/oauth2': {
          target: apiTarget,
          changeOrigin: true,
        },
      },
    },
    build: {
      target: 'es2020',
      chunkSizeWarningLimit: 1000,
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (!id.includes('node_modules')) return undefined;
            if (id.includes('/echarts/') || id.includes('/zrender/')) return 'vendor-echarts';
            if (id.includes('/element-plus/') || id.includes('/@element-plus/')) return 'vendor-element';
            if (
              id.includes('/vue/') ||
              id.includes('/@vue/') ||
              id.includes('/vue-router/') ||
              id.includes('/pinia/')
            ) {
              return 'vendor-vue';
            }
            return undefined;
          },
        },
      },
    },
    test: {
      environment: 'happy-dom',
      globals: true,
      include: ['src/**/*.test.ts'],
    },
  };
});
