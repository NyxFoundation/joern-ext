<?php

function render(string $template): string
{
    return file_get_contents(__DIR__ . '/views/' . $template);
}

$page = $_GET['page'];
echo render($page);
