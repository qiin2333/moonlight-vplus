"""Convert VPlusXR logcat lines from stdin to one CSV row per HUD refresh."""
import csv
import re
import sys

FIELDS = ("seq latch_fps loop_hz target_hz work_p95_us gpu_p95_us long_intervals stereo_status "
          "render_height light_hz depth_age_ms callback_avg_us merged rtt_ms received_fps "
          "decoder_avg_us loss_hundredths_pct source_width source_height side_draw_fps side_cap_fps").split()


def convert(lines, output):
    writer = csv.writer(output)
    writer.writerow(["epoch_seconds", *FIELDS])
    for line in lines:
        match = re.search(r"VPlusXR\s*:\s*perf ([-0-9,]+)\s*$", line)
        if not match:
            continue
        values = match.group(1).split(",")
        if len(values) == len(FIELDS) - 2:  # Pre-P7 diagnostics
            values.extend(["-1", "0"])
        if len(values) == len(FIELDS) and all(re.fullmatch(r"-?\d+", v) for v in values):
            stamp = re.match(r"^\s*(\d+\.\d+)\s", line)
            writer.writerow([stamp.group(1) if stamp else "", *values])


if __name__ == "__main__":
    convert(sys.stdin, sys.stdout)
