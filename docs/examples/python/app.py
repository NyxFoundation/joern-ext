import subprocess
from flask import Flask, request

app = Flask(__name__)


@app.route("/convert", methods=["POST"])
def convert():
    name = request.form["filename"]
    return subprocess.check_output("convert " + name + " out.png", shell=True)
