"""Run the bundled WWE-UIE architecture on survey images."""

import io
import os
from functools import lru_cache
from pathlib import Path

import cv2
import numpy as np
import torch
import torch.nn.functional as F
from PIL import Image

from algorithm.wwe_uie.model import myModel

MAX_INFERENCE_SIDE = int(os.environ.get("WWE_UIE_MAX_SIDE", "640"))
if not 128 <= MAX_INFERENCE_SIDE <= 640:
    raise ValueError("WWE_UIE_MAX_SIDE must be between 128 and 640")


@lru_cache(maxsize=1)
def load_model(checkpoint: Path, device: torch.device):
    weights = torch.load(checkpoint, map_location="cpu", weights_only=True)
    if "state_dict" in weights:
        weights = weights["state_dict"]
    model = myModel(in_channels=3, feature_channels=32, use_white_balance=True)
    model.load_state_dict(
        {key.removeprefix("module."): value for key, value in weights.items()}, strict=True
    )
    return model.to(device).eval()


def as_rgb(image: Image.Image):
    if image.mode == "RGB":
        return image
    if image.format == "PNG" and (image.mode == "I" or image.mode.startswith("I;16")):
        gray = (np.asarray(image, dtype=np.uint32) + 128) // 257
        return Image.fromarray(gray.astype(np.uint8)).convert("RGB")
    return image.convert("RGB")


def native_resolution(rgb, preview, generated):
    if rgb.size == preview.size:
        return Image.fromarray(generated)

    # Apply the model's color correction at native resolution to retain fine detail.
    correction = generated.astype(np.float32) - np.asarray(preview, dtype=np.float32)
    original = np.asarray(rgb)
    output = np.empty_like(original)
    plane = np.empty((rgb.height, rgb.width), dtype=np.float32)
    for channel in range(3):
        cv2.resize(
            correction[:, :, channel], rgb.size, dst=plane, interpolation=cv2.INTER_LINEAR
        )
        plane += original[:, :, channel]
        np.clip(plane, 0, 255, out=plane)
        output[:, :, channel] = np.rint(plane, out=plane)
    return Image.fromarray(output)


def enhance(image: Image.Image, checkpoint: Path, device_name: str) -> bytes:
    device = torch.device(
        f"cuda:{device_name}" if device_name.isdecimal() else device_name
    )
    model = load_model(checkpoint, device)
    rgb = as_rgb(image)
    scale = min(1.0, MAX_INFERENCE_SIDE / max(rgb.size))
    size = tuple(max(1, round(side * scale)) for side in rgb.size)
    preview = rgb if size == rgb.size else rgb.resize(size, Image.Resampling.LANCZOS)
    width, height = preview.size

    tensor = torch.from_numpy(np.array(preview)).permute(2, 0, 1).unsqueeze(0)
    tensor = tensor.to(device=device, dtype=torch.float32).div_(255)
    padded_width = max(8, (width + 3) // 4 * 4)
    padded_height = max(8, (height + 3) // 4 * 4)
    with torch.inference_mode():
        padded = F.pad(
            tensor, (0, padded_width - width, 0, padded_height - height), mode="replicate"
        )
        prediction = model(padded)
        if prediction.shape != padded.shape or not torch.isfinite(prediction).all():
            raise ValueError("WWE-UIE returned invalid pixels")
        generated = (
            prediction[0, :, :height, :width]
            .clamp(0, 1).mul(255).round().to(torch.uint8)
            .permute(1, 2, 0).cpu().numpy()
        )

    enhanced = native_resolution(rgb, preview, generated)
    if image.format == "PNG" and ("A" in image.getbands() or "transparency" in image.info):
        rgba = image if "A" in image.getbands() else image.convert("RGBA")
        enhanced.putalpha(rgba.getchannel("A"))
    buffer = io.BytesIO()
    options = (
        {"quality": 95, "subsampling": 0}
        if image.format == "JPEG"
        else {"compress_level": 3}
    )
    enhanced.save(buffer, format=image.format, **options)
    return buffer.getvalue()
