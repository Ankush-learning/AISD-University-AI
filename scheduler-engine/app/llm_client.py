import json
import os
from abc import ABC, abstractmethod
from typing import Any, Dict, List, Optional, Tuple
import httpx
from pydantic import BaseModel, Field


class LLMToolCall(BaseModel):
    id: str
    name: str
    arguments: Dict[str, Any] = Field(default_factory=dict)
    thought_signature: Optional[str] = None


class LLMResponse(BaseModel):
    content: Optional[str] = None
    tool_calls: List[LLMToolCall] = Field(default_factory=list)


class LLMClientError(RuntimeError):
    """Raised when an LLM API call times out, fails, or returns malformed output."""


class BaseLLMClient(ABC):
    provider_label: str = "custom"

    @abstractmethod
    def invoke(
        self,
        messages: List[Dict[str, Any]],
        tools: List[Dict[str, Any]],
    ) -> LLMResponse:
        raise NotImplementedError


def _parse_json_args(raw: Any) -> Dict[str, Any]:
    if raw is None:
        return {}
    if isinstance(raw, dict):
        return raw
    if isinstance(raw, str):
        raw = raw.strip()
        if not raw:
            return {}
        try:
            parsed = json.loads(raw)
        except json.JSONDecodeError as ex:
            raise LLMClientError(f"Malformed JSON tool arguments from LLM: {ex}") from ex
        if not isinstance(parsed, dict):
            raise LLMClientError("Tool arguments JSON must be an object.")
        return parsed
    raise LLMClientError(f"Unexpected tool arguments type: {type(raw).__name__}")


def _strip_unsupported_gemini_schema_keys(schema: Any) -> Any:
    """Recursively strips JSON Schema fields not accepted by Gemini functionDeclarations."""
    if isinstance(schema, list):
        return [_strip_unsupported_gemini_schema_keys(x) for x in schema]
    if isinstance(schema, dict):
        out: Dict[str, Any] = {}
        for k, v in schema.items():
            if k in ("additionalProperties", "$schema", "title", "default"):
                continue
            out[k] = _strip_unsupported_gemini_schema_keys(v)
        return out
    return schema


class OpenAICompatibleLLMClient(BaseLLMClient):
    """Calls OpenAI or any OpenAI-compatible /chat/completions tool-calling endpoint."""

    def __init__(
        self,
        api_key: str,
        model: str,
        base_url: str = "https://api.openai.com/v1",
        timeout_seconds: float = 25.0,
    ):
        self.api_key = api_key
        self.model = model
        self.base_url = base_url.rstrip("/")
        self.timeout_seconds = timeout_seconds
        self.provider_label = f"openai:{model}"

    def invoke(
        self,
        messages: List[Dict[str, Any]],
        tools: List[Dict[str, Any]],
    ) -> LLMResponse:
        url = f"{self.base_url}/chat/completions"
        payload: Dict[str, Any] = {
            "model": self.model,
            "messages": messages,
            "temperature": 0.0,
        }
        if tools:
            payload["tools"] = tools
            payload["tool_choice"] = "auto"

        timeout = httpx.Timeout(self.timeout_seconds, connect=min(10.0, self.timeout_seconds))
        try:
            with httpx.Client(timeout=timeout) as client:
                resp = client.post(
                    url,
                    headers={
                        "Authorization": f"Bearer {self.api_key}",
                        "Content-Type": "application/json",
                    },
                    json=payload,
                )
            if resp.status_code >= 400:
                raise LLMClientError(f"HTTP {resp.status_code} from LLM endpoint: {resp.text[:240]}")
            data = resp.json()
        except LLMClientError:
            raise
        except Exception as ex:
            raise LLMClientError(f"LLM HTTP request failed: {ex}") from ex

        choices = data.get("choices") or []
        if not choices:
            raise LLMClientError("LLM response contained no choices.")
        msg = choices[0].get("message") or {}

        calls: List[LLMToolCall] = []
        for idx, tc in enumerate(msg.get("tool_calls") or [], start=1):
            fn = tc.get("function") or {}
            name = fn.get("name")
            if not name:
                continue
            calls.append(LLMToolCall(
                id=str(tc.get("id") or f"call_{idx}"),
                name=str(name),
                arguments=_parse_json_args(fn.get("arguments")),
            ))

        return LLMResponse(
            content=msg.get("content"),
            tool_calls=calls,
        )


class GeminiLLMClient(BaseLLMClient):
    """Calls Google Gemini generateContent API with native function calling."""

    def __init__(
        self,
        api_key: str,
        model: str = "gemini-3.5-flash-lite",
        timeout_seconds: float = 25.0,
    ):
        self.api_key = api_key
        self.model = model
        self.timeout_seconds = timeout_seconds
        self.provider_label = f"gemini:{model}"

    def invoke(
        self,
        messages: List[Dict[str, Any]],
        tools: List[Dict[str, Any]],
    ) -> LLMResponse:
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{self.model}:generateContent"

        system_parts: List[Dict[str, str]] = []
        contents: List[Dict[str, Any]] = []
        tool_id_to_name: Dict[str, str] = {}

        for m in messages:
            role = m.get("role")
            if role == "system":
                system_parts.append({"text": str(m.get("content", ""))})
            elif role == "user":
                contents.append({"role": "user", "parts": [{"text": str(m.get("content", ""))}]})
            elif role == "assistant":
                parts: List[Dict[str, Any]] = []
                if m.get("content"):
                    parts.append({"text": str(m["content"])})
                for tc in m.get("tool_calls") or []:
                    fn = tc.get("function") or {}
                    t_name = str(fn.get("name", ""))
                    t_id = str(tc.get("id", ""))
                    if t_id:
                        tool_id_to_name[t_id] = t_name
                    fc_part: Dict[str, Any] = {
                        "functionCall": {
                            "name": t_name,
                            "args": _parse_json_args(fn.get("arguments")),
                        }
                    }
                    if tc.get("thought_signature"):
                        fc_part["thoughtSignature"] = tc["thought_signature"]
                    parts.append(fc_part)
                if parts:
                    contents.append({"role": "model", "parts": parts})
            elif role == "tool":
                t_name = m.get("name") or tool_id_to_name.get(str(m.get("tool_call_id", "")), "tool")
                raw_content = m.get("content", "{}")
                try:
                    resp_obj = json.loads(raw_content) if isinstance(raw_content, str) else raw_content
                    if not isinstance(resp_obj, dict):
                        resp_obj = {"result": resp_obj}
                except Exception:
                    resp_obj = {"result": str(raw_content)}
                contents.append({
                    "role": "user",
                    "parts": [{
                        "functionResponse": {
                            "name": t_name,
                            "response": resp_obj,
                        }
                    }],
                })

        declarations = []
        for t in tools:
            fn = t.get("function") or {}
            declarations.append({
                "name": fn["name"],
                "description": fn.get("description", ""),
                "parameters": _strip_unsupported_gemini_schema_keys(fn.get("parameters", {"type": "object", "properties": {}})),
            })

        payload: Dict[str, Any] = {
            "contents": contents,
            "generationConfig": {"temperature": 0.0},
        }
        if system_parts:
            payload["systemInstruction"] = {"parts": system_parts}
        if declarations:
            payload["tools"] = [{"functionDeclarations": declarations}]

        timeout = httpx.Timeout(self.timeout_seconds, connect=min(10.0, self.timeout_seconds))
        try:
            with httpx.Client(timeout=timeout) as client:
                resp = client.post(
                    url,
                    headers={
                        "x-goog-api-key": self.api_key,
                        "Content-Type": "application/json",
                    },
                    json=payload,
                )
            if resp.status_code >= 400:
                raise LLMClientError(f"HTTP {resp.status_code} from Gemini API: {resp.text[:240]}")
            data = resp.json()
        except LLMClientError:
            raise
        except Exception as ex:
            raise LLMClientError(f"Gemini HTTP request failed: {ex}") from ex

        candidates = data.get("candidates") or []
        if not candidates:
            raise LLMClientError("Gemini response contained no candidates.")
        parts = ((candidates[0].get("content") or {}).get("parts")) or []

        text_chunks: List[str] = []
        calls: List[LLMToolCall] = []
        for idx, p in enumerate(parts, start=1):
            if "text" in p and p["text"]:
                text_chunks.append(str(p["text"]))
            if "functionCall" in p:
                fc = p["functionCall"]
                calls.append(LLMToolCall(
                    id=f"gemini_call_{idx}",
                    name=str(fc.get("name", "")),
                    arguments=_parse_json_args(fc.get("args")),
                    thought_signature=p.get("thoughtSignature"),
                ))

        return LLMResponse(
            content="\n".join(text_chunks).strip() or None,
            tool_calls=calls,
        )


class AnthropicLLMClient(BaseLLMClient):
    """Calls Anthropic Messages API with tool calling."""

    def __init__(
        self,
        api_key: str,
        model: str = "claude-3-5-haiku-latest",
        timeout_seconds: float = 25.0,
    ):
        self.api_key = api_key
        self.model = model
        self.timeout_seconds = timeout_seconds
        self.provider_label = f"anthropic:{model}"

    def invoke(
        self,
        messages: List[Dict[str, Any]],
        tools: List[Dict[str, Any]],
    ) -> LLMResponse:
        system_chunks: List[str] = []
        anth_msgs: List[Dict[str, Any]] = []

        for m in messages:
            role = m.get("role")
            if role == "system":
                system_chunks.append(str(m.get("content", "")))
            elif role == "user":
                anth_msgs.append({"role": "user", "content": str(m.get("content", ""))})
            elif role == "assistant":
                blocks: List[Dict[str, Any]] = []
                if m.get("content"):
                    blocks.append({"type": "text", "text": str(m["content"])})
                for tc in m.get("tool_calls") or []:
                    fn = tc.get("function") or {}
                    blocks.append({
                        "type": "tool_use",
                        "id": str(tc.get("id", "call_1")),
                        "name": str(fn.get("name", "")),
                        "input": _parse_json_args(fn.get("arguments")),
                    })
                if blocks:
                    anth_msgs.append({"role": "assistant", "content": blocks})
            elif role == "tool":
                anth_msgs.append({
                    "role": "user",
                    "content": [{
                        "type": "tool_result",
                        "tool_use_id": str(m.get("tool_call_id", "call_1")),
                        "content": str(m.get("content", "")),
                    }],
                })

        anth_tools = []
        for t in tools:
            fn = t.get("function") or {}
            anth_tools.append({
                "name": fn["name"],
                "description": fn.get("description", ""),
                "input_schema": fn.get("parameters", {"type": "object", "properties": {}}),
            })

        payload: Dict[str, Any] = {
            "model": self.model,
            "max_tokens": 1024,
            "temperature": 0.0,
            "messages": anth_msgs,
        }
        if system_chunks:
            payload["system"] = "\n\n".join(system_chunks)
        if anth_tools:
            payload["tools"] = anth_tools

        timeout = httpx.Timeout(self.timeout_seconds, connect=min(10.0, self.timeout_seconds))
        try:
            with httpx.Client(timeout=timeout) as client:
                resp = client.post(
                    "https://api.anthropic.com/v1/messages",
                    headers={
                        "x-api-key": self.api_key,
                        "anthropic-version": "2023-06-01",
                        "Content-Type": "application/json",
                    },
                    json=payload,
                )
            if resp.status_code >= 400:
                raise LLMClientError(f"HTTP {resp.status_code} from Anthropic API: {resp.text[:240]}")
            data = resp.json()
        except LLMClientError:
            raise
        except Exception as ex:
            raise LLMClientError(f"Anthropic HTTP request failed: {ex}") from ex

        text_chunks: List[str] = []
        calls: List[LLMToolCall] = []
        for idx, blk in enumerate(data.get("content") or [], start=1):
            btype = blk.get("type")
            if btype == "text" and blk.get("text"):
                text_chunks.append(str(blk["text"]))
            elif btype == "tool_use":
                calls.append(LLMToolCall(
                    id=str(blk.get("id") or f"anth_call_{idx}"),
                    name=str(blk.get("name", "")),
                    arguments=_parse_json_args(blk.get("input")),
                ))

        return LLMResponse(
            content="\n".join(text_chunks).strip() or None,
            tool_calls=calls,
        )


def create_llm_client_from_env() -> Tuple[Optional[BaseLLMClient], str]:
    """
    Constructs a configured LLM client from LLM_PROVIDER, LLM_MODEL, LLM_API_KEY
    (and optional LLM_BASE_URL, LLM_TIMEOUT_SECONDS).
    Returns (client_or_None, reason_or_provider_label).
    """
    api_key = (os.getenv("LLM_API_KEY") or "").strip()
    provider = (os.getenv("LLM_PROVIDER") or "openai").strip().lower()
    model = (os.getenv("LLM_MODEL") or "").strip()
    base_url = (os.getenv("LLM_BASE_URL") or "https://api.openai.com/v1").strip()
    try:
        timeout_s = float(os.getenv("LLM_TIMEOUT_SECONDS") or "25")
    except ValueError:
        timeout_s = 25.0

    if not api_key:
        return None, "LLM_API_KEY is not configured; using deterministic keyword fallback router."

    if provider in ("openai", "openai_compatible"):
        resolved_model = model or "gpt-4o-mini"
        return OpenAICompatibleLLMClient(api_key, resolved_model, base_url=base_url, timeout_seconds=timeout_s), f"{provider}:{resolved_model}"
    if provider == "gemini":
        resolved_model = model or "gemini-3.5-flash-lite"
        return GeminiLLMClient(api_key, resolved_model, timeout_seconds=timeout_s), f"gemini:{resolved_model}"
    if provider == "anthropic":
        resolved_model = model or "claude-3-5-haiku-latest"
        return AnthropicLLMClient(api_key, resolved_model, timeout_seconds=timeout_s), f"anthropic:{resolved_model}"

    return None, f"Unsupported LLM_PROVIDER '{provider}'; using deterministic keyword fallback router."
