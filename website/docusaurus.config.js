// @ts-check
import { themes as prismThemes } from 'prism-react-renderer';

/** @type {import('@docusaurus/types').Config} */
const config = {
  title: 'Netivot',
  tagline: 'PostgreSQL-Native Declarative Saga Execution Coordinator',
  url: 'https://ananiaslitz.github.io',
  baseUrl: process.env.DOCUSAURUS_BASE_URL || '/',
  organizationName: 'Ananiaslitz',
  projectName: 'netivot',
  onBrokenLinks: 'throw',

  i18n: {
    defaultLocale: 'en',
    locales: ['en'],
  },

  markdown: {
    mermaid: true,
    hooks: {
      onBrokenMarkdownLinks: 'warn',
    },
  },
  themes: ['@docusaurus/theme-mermaid'],

  presets: [
    [
      'classic',
      /** @type {import('@docusaurus/preset-classic').Options} */
      ({
        docs: {
          routeBasePath: '/',
          sidebarPath: './sidebars.js',
          editUrl: 'https://github.com/Ananiaslitz/netivot/tree/main/website/',
        },
        blog: false,
        theme: {
          customCss: './src/css/custom.css',
        },
      }),
    ],
  ],

  themeConfig:
    /** @type {import('@docusaurus/preset-classic').ThemeConfig} */
    ({
      colorMode: {
        defaultMode: 'dark',
        respectPrefersColorScheme: true,
      },
      mermaid: {
        theme: { light: 'neutral', dark: 'dark' },
      },
      navbar: {
        title: 'Netivot',
        items: [
          {
            type: 'docSidebar',
            sidebarId: 'docsSidebar',
            position: 'left',
            label: 'Documentation',
          },
          {
            href: 'https://github.com/Ananiaslitz/netivot',
            label: 'GitHub',
            position: 'right',
          },
        ],
      },
      footer: {
        style: 'dark',
        links: [
          {
            title: 'Docs',
            items: [
              { label: 'Overview', to: '/' },
              { label: '5-Minute Quickstart', to: '/quickstart' },
              { label: 'Kubernetes & Helm', to: '/operations-helm' },
            ],
          },
          {
            title: 'Engineering',
            items: [
              { label: 'YAML & CEL DSL', to: '/workflows-yaml-cel' },
              { label: 'Security & RBAC', to: '/security-rbac' },
              { label: 'Benchmarks & Sizing', to: '/benchmarks-sizing' },
            ],
          },
          {
            title: 'Project',
            items: [
              { label: 'GitHub Repository', href: 'https://github.com/Ananiaslitz/netivot' },
            ],
          },
        ],
        copyright: `Copyright © ${new Date().getFullYear()} Netivot Contributors. Apache License 2.0.`,
      },
      prism: {
        theme: prismThemes.github,
        darkTheme: prismThemes.dracula,
        additionalLanguages: ['kotlin', 'yaml', 'bash', 'json'],
      },
    }),
};

export default config;
