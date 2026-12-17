(function () {
  const host = window.location.hostname;
  const isLocalOrSameOrigin =
    host === 'localhost' ||
    host === '127.0.0.1' ||
    host === 'fluxgate.sohamsood.tech' ||
    host === 'fluxgate-bvjt.onrender.com';

  // When hosted separately (e.g., on Vercel), point API calls to the Render backend.
  window.FLUXGATE_API_URL =
    window.FLUXGATE_API_URL || (isLocalOrSameOrigin ? '' : 'https://fluxgate.sohamsood.tech');
})();
