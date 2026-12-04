import axios from 'axios'

// No default Content-Type: axios sets application/json itself for object bodies, and leaves
// FormData alone so the browser sends multipart with its boundary. A forced
// 'application/json' default made axios convert FormData to JSON ({} for the file), so
// document upload and CSV import failed with 415. See client.test.ts.
const client = axios.create({
  baseURL: '/api',
  withCredentials: true,
})

client.interceptors.response.use(
  (res) => res,
  (error) => {
    if (error.response?.status === 401) {
      // Token expired or not authenticated - let callers decide what to do
    }
    return Promise.reject(error)
  }
)

export default client
