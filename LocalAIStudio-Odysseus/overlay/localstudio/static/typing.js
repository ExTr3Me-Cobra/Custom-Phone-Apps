// Medusa AI Studio: typing help in the message box.
//
// * The first letter of the message, and of each new sentence or line, is capitalised.
// * Common misspellings are fixed as soon as the word is finished (space or punctuation).
//
// Everything is worked out on this PC from the short list below; nothing is looked up anywhere.
// Backspace straight after a fix puts back what you typed, and Ctrl+Z undoes it too. It leaves
// alone anything that starts with "/", text inside `backticks`, and words with digits, slashes
// or dots in them (file names, paths, addresses).

const KEY = 'ls-typing-help';
export const typingHelpOn = () => { try { return localStorage.getItem(KEY) !== 'off'; } catch (_) { return true; } };
export function setTypingHelp(on) { try { localStorage.setItem(KEY, on ? 'on' : 'off'); } catch (_) {} }

// wrong -> right. Only spellings that are never a real word on their own.
const FIXES = Object.fromEntries(`
teh the|hte the|taht that|thta that|tihs this|thsi this|adn and|nad and|anf and|ot to|fo of|si is|wiht with|wtih with
whit with|waht what|whta what|wehn when|whne when|wich which|whcih which|becuase because|becasue because|beacuse because
becouse because|beleive believe|belive believe|recieve receive|recieved received|acheive achieve|acheived achieved
definately definitely|definatly definitely|defiantly definitely|seperate separate|seperately separately|occured occurred
occurence occurrence|occuring occurring|untill until|tommorow tomorrow|tommorrow tomorrow|tomorow tomorrow|togehter together
wierd weird|freind friend|freinds friends|thier their|thats that's|whats what's|heres here's|theres there's|wheres where's
dont don't|doesnt doesn't|didnt didn't|isnt isn't|wasnt wasn't|arent aren't|werent weren't|cant can't|couldnt couldn't
shouldnt shouldn't|wouldnt wouldn't|wont won't|havent haven't|hasnt hasn't|hadnt hadn't|aint ain't|im I'm|ive I've
youre you're|youve you've|youll you'll|youd you'd|theyre they're|theyve they've|theyll they'll|hes he's|shes she's
itll it'll|thatll that'll|whos who's|lets let's|i I|i'm I'm|i've I've|i'll I'll|i'd I'd|alot a lot|aswell as well
noone no one|infact in fact|accomodate accommodate|acommodate accommodate|adress address|agian again|agin again
alright alright|allways always|alwasy always|amoung among|anwser answer|apparantly apparently|arguement argument
basicly basically|begining beginning|buisness business|calender calendar|catagory category|cheif chief|collegue colleague
comming coming|commited committed|completly completely|concious conscious|copywrite copyright|diffrent different
dissapear disappear|dissapoint disappoint|embarass embarrass|enviroment environment|excelent excellent|existance existence
experiance experience|expirience experience|familar familiar|finaly finally|foriegn foreign|fourty forty|goverment government
gaurd guard|garentee guarantee|happend happened|harrass harass|heigth height|humerous humorous|immediatly immediately
independant independent|intresting interesting|knowlege knowledge|liason liaison|libary library|lisence license
maintainance maintenance|mispell misspell|neccessary necessary|necesary necessary|noticable noticeable|ocasion occasion
occassion occasion|oppurtunity opportunity|orignal original|peice piece|posession possession|prefered preferred
probaly probably|probly probably|proabbly probably|publically publicly|realy really|reccomend recommend|recomend recommend
refered referred|relevent relevant|religous religious|remeber remember|rember remember|resturant restaurant|rythm rhythm
saftey safety|sentance sentence|similiar similar|sincerly sincerely|speach speech|succesful successful|sucessful successful
suprise surprise|surprize surprise|tendancy tendency|therefor therefore|threshhold threshold|tounge tongue|truely truly
unfortunatly unfortunately|usefull useful|usualy usually|vaccum vacuum|vegtable vegetable|wether whether|writting writing
yuo you|yoru your|hwo how|woudl would|coudl could|shoudl should|somthing something|soemthing something|sometihng something
anyhting anything|evrything everything|everthing everything|nothign nothing|thign thing|thnig thing|thikn think|tihnk think
knwo know|konw know|jsut just|juts just|liek like|lkie like|mkae make|amke make|tkae take|wnat want|watn want|nwo now
abotu about|baout about|aobut about|form from|ahve have|hvae have|haev have|ened need|nede need|cna can|acn can|dose does
doign doing|goign going|gonig going|beign being|comign coming|lookign looking|workign working|tryign trying|usign using
windwos windows|comptuer computer|compuer computer|pasword password|passwrod password|flie file|fiel file|foler folder
foldr folder|scirpt script|scritp script|powershel powershell|pwoershell powershell|isntall install|intall install
udpate update|updaet update|setings settings|settigns settings|defualt default|deafult default|expiramental experimental
exprimental experimental|dissapabout disappear|adn and|pls please|plz please|thx thanks|recieveing receiving
`.split(/[|\n]/).map((p) => p.trim()).filter(Boolean).map((p) => { const i = p.indexOf(' '); return [p.slice(0, i), p.slice(i + 1)]; })
  .filter(([a, b]) => a && b && a !== b));
delete FIXES.form;      // "form" is a real word
delete FIXES.dose;      // so is "dose"
delete FIXES.lets;      // and "lets"
delete FIXES.ot; delete FIXES.fo; delete FIXES.si;   // too short to be sure of

// The big word list (82,000 English words with how common each is; from the open-source SymSpell
// project, MIT licence) is a file inside the app. It is read from this PC only, never the internet.
// A word that is not in the list is changed only when exactly one real word is a single slip away
// (one letter wrong, missing, extra, or two swapped) or one candidate is far more common than the rest.
let WORDS = null, KNOWN = null;   // KNOWN: 50,000 known misspellings and their one correct word (from the codespell project's list, CC BY-SA 3.0)
const KEEP = new Set('demi medusa qwen gemma ollama powershell viper abliterated unfiltered wifi crypto artifact artifacts backend frontend login logout signup popup dropdown hotkey username webcam emoji selfie screenshot screenshots chatbot offline online sidebar toggle spreadsheet playlist podcast plugin plugins gonna wanna gotta kinda sorta yeah yep nope lol idk imo btw tbh omg haha hmm ok okay cuz tho thru yall aint'.split(' '));
const LEARNED_KEY = 'ls-typing-keep';
const learned = new Set((() => { try { return JSON.parse(localStorage.getItem(LEARNED_KEY) || '[]'); } catch (_) { return []; } })());
function learn(word) {
  learned.add(word.toLowerCase());
  try { localStorage.setItem(LEARNED_KEY, JSON.stringify([...learned].slice(-500))); } catch (_) {}
}
export async function loadWords(url = new URL('./words-en.txt?v=1', import.meta.url)) {
  if (WORDS) return WORDS;
  const text = await (await fetch(url)).text();
  const map = new Map();
  for (const line of text.split('\n')) { const i = line.indexOf(' '); if (i > 0) map.set(line.slice(0, i), +line.slice(i + 1)); }
  const known = new Map();
  try {
    const more = await (await fetch(new URL('./fixes-en.txt?v=1', import.meta.url))).text();
    for (const line of more.split('\n')) { const i = line.indexOf(' '); if (i > 0) known.set(line.slice(0, i), line.slice(i + 1)); }
  } catch (_) {}
  KNOWN = known;
  WORDS = map;
  return map;
}
const ABC = 'abcdefghijklmnopqrstuvwxyz';
export function guess(word) {
  if (!WORDS || word.length < 4 || word.length > 24 || !/^[a-z]+$/.test(word)) return null;
  if (KEEP.has(word) || learned.has(word)) return null;
  const listed = KNOWN && KNOWN.get(word);
  if (listed) return listed;
  if (WORDS.has(word) || word.length < 6) return null;
  const found = new Map();
  const tryIt = (w) => { const n = WORDS.get(w); if (n !== undefined && w !== word) found.set(w, n); };
  for (let i = 0; i <= word.length; i++) {
    const a = word.slice(0, i), b = word.slice(i);
    if (b) tryIt(a + b.slice(1));
    if (b.length > 1) tryIt(a + b[1] + b[0] + b.slice(2));
    for (const c of ABC) { if (b) tryIt(a + c + b.slice(1)); tryIt(a + c + b); }
  }
  if (!found.size) return null;
  const ranked = [...found].sort((x, y) => y[1] - x[1]);
  const [best, score] = ranked[0];
  if (score < 60) return null;                                    // too rare a word to be sure of
  if (best[0] !== word[0] && word.length < 6) return null;        // people rarely get the first letter wrong
  if (ranked.length > 1 && score - ranked[1][1] < 12) return null; // two likely words: leave it underlined
  return best;
}

const NO_CAP_AFTER = /(?:^|\s)(?:e\.g|i\.e|etc|vs|mr|mrs|ms|dr|st|no|approx|inc|ltd|\w)\.$/i;   // "e.g. the", "v. 2"
const BOUNDARY = /^[\s.,!?;:)\]"]$/;

function inCode(before) {
  if ((before.match(/```/g) || []).length % 2) return true;
  const line = before.slice(before.lastIndexOf('\n') + 1).replace(/```/g, '');
  return (line.match(/`/g) || []).length % 2 === 1;
}
const isCommand = (text) => /^\s*\//.test(text);

// Replace [from, to) with text, keeping Ctrl+Z working, and put the caret back after it.
function swap(el, from, to, text, caretAfter) {
  el.setSelectionRange(from, to);
  let ok = false;
  try { ok = document.execCommand('insertText', false, text); } catch (_) {}
  if (!ok) el.setRangeText(text, from, to, 'end');
  el.setSelectionRange(caretAfter, caretAfter);
}

export function initTypingHelp(el) {
  if (!el || el.dataset.lsTyping) return;
  el.dataset.lsTyping = '1';
  el.setAttribute('spellcheck', 'true');
  el.setAttribute('autocapitalize', 'sentences');
  loadWords().catch((e) => console.warn('Medusa AI Studio: word list not loaded', e));
  let busy = false, lastFix = null;       // lastFix: { at, typed, fixed, end } for Backspace-to-undo

  el.addEventListener('beforeinput', (e) => {
    if (busy || !lastFix || e.inputType !== 'deleteContentBackward') { if (e.inputType !== 'insertText') lastFix = e.inputType === 'deleteContentBackward' ? lastFix : null; return; }
    const f = lastFix; lastFix = null;
    if (el.selectionStart !== el.selectionEnd || el.selectionStart !== f.end) return;
    if (el.value.slice(f.at, f.end) !== f.fixed + f.tail) return;
    // Backspace right after a fix: put back exactly what was typed.
    e.preventDefault();
    learn(f.typed);      // you put it back, so it is never changed again
    busy = true;
    swap(el, f.at, f.end, f.typed + f.tail, f.at + f.typed.length + f.tail.length);
    busy = false;
  });

  el.addEventListener('input', (e) => {
    if (busy || e.isComposing || e.inputType !== 'insertText' || !e.data || e.data.length !== 1) return;
    if (!typingHelpOn()) return;
    const pos = el.selectionStart;
    if (pos !== el.selectionEnd || pos < 1) return;
    const text = el.value, ch = e.data, before = text.slice(0, pos - 1);
    if (isCommand(text) || inCode(before)) return;

    // 1. A finished word: fix a known misspelling.
    if (BOUNDARY.test(ch)) {
      const m = /([A-Za-z']+)$/.exec(before);
      if (!m) return;
      const typed = m[1], at = before.length - typed.length, prev = before[at - 1] || '';
      if (/[\\/.@#:_\-\d]/.test(prev)) return;                       // part of a path, address or name
      if (learned.has(typed.toLowerCase())) return;
      const right = FIXES[typed.toLowerCase()] || (typed === typed.toLowerCase() || at === 0 || /[.!?\n]\s*$/.test(before.slice(0, at)) ? guess(typed.toLowerCase()) : null);
      if (!right || typed === right) return;
      if (typed !== typed.toLowerCase() && typed !== typed[0].toUpperCase() + typed.slice(1).toLowerCase()) return;  // ALL CAPS or mixed: leave it
      const fixed = typed[0] === typed[0].toUpperCase() && typed.toLowerCase() !== 'i' ? right[0].toUpperCase() + right.slice(1) : right;
      busy = true;
      swap(el, at, pos - 1, fixed, at + fixed.length + 1);
      busy = false;
      lastFix = { at, typed, fixed, tail: ch, end: at + fixed.length + 1 };
      return;
    }
    lastFix = null;

    // 2. The first letter of the message, a sentence or a line.
    if (ch >= 'a' && ch <= 'z') {
      const lead = before.replace(/[ \t]+$/, '');
      const spaced = lead.length < before.length;
      const start = lead === '' || lead.endsWith('\n')
        || (spaced && /[.!?]["')\]]?$/.test(lead) && !NO_CAP_AFTER.test(lead) && !/\.\.$/.test(lead));
      if (!start) return;
      busy = true;
      swap(el, pos - 1, pos, ch.toUpperCase(), pos);
      busy = false;
    }
  });
}
