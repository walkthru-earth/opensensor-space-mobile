// A webpack loader. Webpack writes the path of this checkout where a module keeps its own address. Skiko and
// SQLite keep it only to derive a folder, so the address of the page or worker takes its place. The line that finds the wasm
// file stays as it is.
module.exports = (source) => {
  const kept = '_scriptName = import.meta.url';
  if (!source.includes(kept)) throw new Error('Skiko or SQLite no longer keeps its address this way, see web/webpack.config.d/page.js');
  return source.replace(kept, '_scriptName = location.href');
};
