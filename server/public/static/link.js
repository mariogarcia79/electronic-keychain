// Only reads the address and the fragment (#) to hand them to the app. Makes no requests.
(function () {
  'use strict';
  var id = (location.pathname.match(/^\/link\/([A-Za-z0-9_-]{22})$/) || [])[1];
  var secret = location.hash.slice(1);
  var ok = id && /^[A-Za-z0-9_-]{43}$/.test(secret);
  var open = document.getElementById('open');
  if (!ok) {
    document.getElementById('bad').hidden = false;
    open.hidden = true;
    document.getElementById('copy').hidden = true;
    return;
  }
  open.href = 'ojos://link/' + id + '#' + secret;
  document.getElementById('copy').addEventListener('click', function () {
    var done = function () { document.getElementById('copied').hidden = false; };
    if (navigator.clipboard) navigator.clipboard.writeText(location.href).then(done, done);
  });
})();
