const { CopyRspackPlugin } = require('@rspack/core');
const config = require('openmrs/default-rspack-config');

config.scriptRuleConfig.exclude = /node_modules\/(?!@openmrs\/)/;

// The WHO growth standard tables are GPL-3 data (who-growth-standards/NOTICE.md). They are built as
// files of their own, apart from this package's code, and their licence and notice go with them.
config.optimizationConfig.splitChunks = {
  cacheGroups: {
    whoGrowthStandards: {
      test: /[\\/]who-growth-standards[\\/].*\.json$/,
      name: (module) => `who-growth-standards.${/([^\\/]+)\.json$/.exec(module.resource)[1]}`,
      chunks: 'all',
      enforce: true,
    },
  },
};
// additionalConfig adds to the default plugins; overrides would replace them.
config.additionalConfig.plugins = [
  new CopyRspackPlugin({
    patterns: ['LICENSE', 'NOTICE.md'].map((file) => ({
      from: `who-growth-standards/${file}`,
      to: `who-growth-standards.${file}`,
      toType: 'file',
    })),
  }),
];

module.exports = config;
