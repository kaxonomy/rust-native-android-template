"""Recover a template operation interrupted by process termination."""

import argparse

from common import recover, run_cli


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--interrupted", required=True, action="store_true",
                        help="confirm that no template command is still running")
    parser.parse_args()
    recover()
    print("Recovered the interrupted template operation.")


if __name__ == "__main__":
    run_cli(main)
