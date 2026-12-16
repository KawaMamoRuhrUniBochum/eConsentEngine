import DOMPurify from 'dompurify';

/**
 * Template text is HTML written in gICS and uploaded by staff. It is cleaned before it is shown:
 * no scripts, no links (a kiosk tablet must not navigate away), no forms, no images or embedded content.
 * Inline styles stay, because the official texts use them for borders and shading.
 */
const CONFIG = {
  FORBID_TAGS: ['a', 'form', 'input', 'button', 'textarea', 'select', 'option', 'iframe', 'frame', 'object',
    'embed', 'script', 'style', 'link', 'meta', 'base', 'svg', 'math', 'img', 'picture', 'video', 'audio', 'source'],
  FORBID_ATTR: ['id', 'name', 'srcset', 'src', 'href', 'action', 'formaction'],
  KEEP_CONTENT: true,
};

export function clean(html) {
  return DOMPurify.sanitize(html ?? '', CONFIG);
}

export default function Html({ html, className = '' }) {
  if (!html || !html.trim()) return null;
  // eslint-disable-next-line react/no-danger
  return <div className={`rich ${className}`} dangerouslySetInnerHTML={{ __html: clean(html) }} />;
}
