/// <reference lib="webworker" />

import { AutoImageProcessor, AutoModelForImageClassification, RawImage, env } from '@huggingface/transformers'
import wasm from 'onnxruntime-web/ort-wasm-simd-threaded.wasm?url'
import factory from 'onnxruntime-web/ort-wasm-simd-threaded.mjs?url'
import asyncWasm from 'onnxruntime-web/ort-wasm-simd-threaded.asyncify.wasm?url'
import asyncFactory from 'onnxruntime-web/ort-wasm-simd-threaded.asyncify.mjs?url'

env.allowLocalModels = false
env.useBrowserCache = true

// Keep the runtime variant selected by Transformers.js, including older Safari.
const runtime = env.backends.onnx.wasm
if (runtime) {
  const paths = runtime.wasmPaths
  const asyncify = typeof paths === 'object' && String(paths.wasm).includes('.asyncify.')
  runtime.wasmPaths = {
    wasm: new URL(asyncify ? asyncWasm : wasm, self.location.href).href,
    mjs: new URL(asyncify ? asyncFactory : factory, self.location.href).href,
  }
}

const MODEL_ID = 'onnx-community/swin-finetuned-food101-ONNX'
const MODEL_REVISION = 'e5e50bfc6425aa546f3b4421ca8bd79d0dd610b8'
let processorPromise: ReturnType<typeof AutoImageProcessor.from_pretrained> | null = null
let modelPromise: ReturnType<typeof AutoModelForImageClassification.from_pretrained> | null = null
let activeRequestId = 0

const post = (requestId: number, message: Record<string, unknown>) => {
  if (requestId === activeRequestId) self.postMessage({ ...message, requestId })
}

const getProcessor = () => {
  if (!processorPromise) processorPromise = AutoImageProcessor.from_pretrained(MODEL_ID, { revision: MODEL_REVISION })
  return processorPromise
}

const getModel = (requestId: number) => {
  if (!modelPromise) {
    modelPromise = AutoModelForImageClassification.from_pretrained(MODEL_ID, {
      revision: MODEL_REVISION,
      device: 'wasm',
      dtype: 'q4',
      progress_callback: (progress) => {
        if (progress.status === 'progress' && progress.file?.endsWith('.onnx')) {
          post(requestId, {
            type: 'progress',
            progress: Math.round((progress.loaded / progress.total) * 100) || 0,
            loaded: progress.loaded,
            total: progress.total,
          })
        }
      },
    })
  }
  return modelPromise
}

self.onmessage = async (event: MessageEvent<{ type: string; image?: string; requestId?: number }>) => {
  if (event.data.type !== 'analyze' || !event.data.image || !event.data.requestId) return
  const requestId = event.data.requestId
  activeRequestId = requestId
  try {
    post(requestId, { type: 'stage', stage: 'model' })
    const [processor, model] = await Promise.all([getProcessor(), getModel(requestId)])
    if (requestId !== activeRequestId) return
    post(requestId, { type: 'stage', stage: 'recognizing' })
    const image = await RawImage.fromURL(event.data.image)
    const inputs = await processor(image)
    const output = await model(inputs)
    const logits = output.logits.data as Float32Array
    const max = Math.max(...logits)
    const exponents = Array.from(logits, (value) => Math.exp(value - max))
    const sum = exponents.reduce((total, value) => total + value, 0)
    const labels = (model.config as unknown as { id2label: Record<number, string> }).id2label
    const predictions = exponents
      .map((value, index) => ({ label: labels[index], score: value / sum }))
      .sort((a, b) => b.score - a.score)
      .slice(0, 3)
    post(requestId, { type: 'result', predictions })
  } catch (error) {
    if (requestId === activeRequestId) {
      processorPromise = null
      modelPromise = null
    }
    post(requestId, {
      type: 'error',
      message: error instanceof Error ? error.message : 'Could not start recognition',
    })
  }
}

export {}
