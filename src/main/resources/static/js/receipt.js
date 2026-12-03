// Comprobante para quien pagó, en las páginas públicas: el texto lo redacta el servidor (solo de
// cobros ya pagados); aquí se comparte o se copia.

/**
 * @param {() => Promise<{text:string}>} fetchReceipt pide el comprobante al servidor
 * @param {(msg:string) => void} toast
 */
export async function saveReceipt(fetchReceipt, toast) {
  let receipt;
  try { receipt = await fetchReceipt(); }
  catch (e) { toast(e.message || 'No se pudo generar el comprobante.'); return; }
  if (navigator.share) {
    try { await navigator.share({ title: 'Comprobante de pago', text: receipt.text }); return; }
    catch (e) { if (e.name === 'AbortError') { return; } /* si no se pudo compartir, se copia */ }
  }
  try {
    await navigator.clipboard.writeText(receipt.text);
    toast('Comprobante copiado. Pégalo en tus notas o en un mensaje para guardarlo.');
  } catch (e) {
    toast('No se pudo copiar el comprobante. Inténtalo de nuevo.');
  }
}
