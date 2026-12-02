const express = require('express');
const { exec } = require('child_process');

const app = express();

app.get('/lookup', (req, res) => {
  const domain = req.query.domain;
  exec('whois ' + domain, (err, stdout) => res.send(stdout));
});

app.listen(3000);
