// The page around check.mjs, two buttons, the steps and a result without any id of the board.
import { SERVICE } from './protocol.mjs';
import { STEPS, describe, knownDevice, runCheck } from './check.mjs';

const at = (id) => document.getElementById(id);
const bluetooth = navigator.bluetooth;
/** The board of this page. A reload forgets it, which is what the second button tests. */
let last = null;

function element(tag, text) {
  const made = document.createElement(tag);
  made.textContent = text;
  return made;
}

async function support() {
  if (!window.isSecureContext) return 'This address is not secure, so the browser gives no Bluetooth. Open the page through localhost.';
  if (!bluetooth) return 'This browser has no Web Bluetooth. Safari and Firefox do not have it. Use Chrome or Edge.';
  if (!await bluetooth.getAvailability()) return 'Bluetooth is off or missing on this computer, or the browser may not use it. Turn it on and reload.';
  return null;
}

/** Shows one run. [find] gives the board and says how it was found. */
async function run(title, find, options) {
  at('start').disabled = at('again').disabled = true;
  at('steps').replaceChildren();
  at('info').replaceChildren();
  const lines = [`${title}, ${new Date().toISOString()}`, navigator.userAgent];
  const say = (name, state, text) => {
    lines.push(`${state}, ${name}. ${text}`);
    return `${name}, ${state}. ${text}`;
  };
  try {
    let found;
    try { found = await find(); } catch (error) {
      // Closing the list of the browser ends here too, with NotFoundError.
      at('steps').append(element('li', say('Find the board', 'failed', describe(error))));
      return;
    }
    last = found.device;
    at('steps').append(element('li', say('Find the board', 'passed', found.text)));
    let item;
    const tell = ({ name, state, text }) => {
      if (state === 'running') at('steps').append(item = element('li', `${STEPS[name]}, running.`));
      else item.textContent = say(STEPS[name], state, text);
    };
    const { info } = await runCheck(found.device, { ...options, tell });
    for (const [key, value] of Object.entries(info ?? {})) at('info').append(element('dt', key), element('dd', String(value)));
  } finally {
    at('result').textContent = lines.join('\n');
    at('start').disabled = at('again').disabled = false;
  }
}

at('start').addEventListener('click', () => run('Pairing test', async () => {
  const device = await bluetooth.requestDevice({ filters: [{ services: [SERVICE] }] });
  return { device, text: 'Chosen in the list of the browser.' };
}));
at('again').addEventListener('click', () => run(last ? 'Connect again, same page' : 'Connect again, after a reload', () => knownDevice(bluetooth, last), { infoOnly: true }));

const problem = await support();
at('support').textContent = problem ?? 'This browser has Web Bluetooth. Have the six digits of the board ready.';
at('start').disabled = at('again').disabled = problem !== null;
