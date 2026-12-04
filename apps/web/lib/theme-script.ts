/**
 * Pre-paint theme bootstrap, rendered inline in <head> by the root layout. It mirrors what
 * next-themes does on hydration (class "light"/"dark" on <html>, color-scheme, "theme" key in
 * localStorage, "system" by default) so there is no flash of the wrong theme.
 *
 * It is a fixed string so the strict Content-Security-Policy can allow it by its SHA-256 hash
 * (lib/csp.ts) instead of a nonce: the root layout is shared by statically rendered portal pages,
 * which cannot carry a per-request nonce. Any edit here changes the hash automatically.
 */
export const THEME_INIT_SCRIPT =
  '(function(){try{var d=document.documentElement,t=localStorage.getItem("theme")||"system";' +
  'if(t==="system")t=matchMedia("(prefers-color-scheme: dark)").matches?"dark":"light";' +
  'if(t!=="dark"&&t!=="light")return;d.classList.remove("light","dark");d.classList.add(t);' +
  "d.style.colorScheme=t}catch(e){}})()";
