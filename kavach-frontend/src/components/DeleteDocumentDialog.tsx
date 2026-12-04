import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Trash2 } from 'lucide-react'
import { deleteDocument, documentErrorMessage } from '../api/documents'
import { useItemDialogClose } from './ItemDialog'
import { Button } from './ui/Button'
import { Dialog, DialogClose, DialogContent, DialogDescription, DialogTitle, DialogTrigger } from './ui/Dialog'

/** Danger action in the Edit document dialog. Backup copies survive until they rotate out. */
export function DeleteDocumentDialog({ id, name }: { id: number; name: string }) {
  const [open, setOpen] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const closeItem = useItemDialogClose()
  const qc = useQueryClient()

  const mutation = useMutation({
    mutationFn: () => deleteDocument(id),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['documents'] })
      setOpen(false)
      closeItem()
    },
    onError: async (err) => setError(await documentErrorMessage(err)),
  })

  return (
    <Dialog open={open} onOpenChange={(next) => { setOpen(next); if (next) setError(null) }}>
      <DialogTrigger asChild>
        <Button type="button" variant="danger">
          <Trash2 size={14} aria-hidden="true" />
          Delete
        </Button>
      </DialogTrigger>
      <DialogContent className="max-w-sm">
        <DialogTitle className="text-base font-semibold text-text">Delete document?</DialogTitle>
        <DialogDescription className="mt-1 text-sm text-soft">{name}</DialogDescription>
        <p className="mt-3 text-sm text-soft">
          This permanently removes the document from your vault. This cannot be undone.
        </p>
        <p className="mt-2 text-sm text-soft">
          Copies in your backup folder are kept until they rotate out of the 5 most recent backups.
        </p>
        {error && <p role="alert" className="mt-3 text-xs text-weak-text">{error}</p>}
        <div className="mt-5 flex justify-end gap-3">
          <DialogClose asChild>
            <Button variant="ghost" size="sm">Cancel</Button>
          </DialogClose>
          <Button variant="danger" size="sm" loading={mutation.isPending} onClick={() => mutation.mutate()}>
            Delete
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  )
}
